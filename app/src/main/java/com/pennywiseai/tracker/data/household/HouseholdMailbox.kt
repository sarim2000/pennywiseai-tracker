package com.pennywiseai.tracker.data.household

import android.content.Context
import androidx.core.content.edit
import com.pennywiseai.tracker.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The household mailbox's phone API (household-relay/README.md). It stores and
 * forwards opaque, padded batches; it never sees a content key. Like the AI
 * relay, it is PennyWise's by default or one the user hosts.
 */
@Singleton
class HouseholdMailbox @Inject constructor(@ApplicationContext context: Context) {

    @Serializable data class Challenge(val householdId: String, val challenge: String)
    @Serializable data class Device(val publicKey: String, val tokenHash: String, val signature: String)
    @Serializable private data class Create(val householdId: String, val challenge: String, val devices: List<Device>)
    @Serializable data class Batch(val seq: Long, val epoch: Long, val data: String)
    @Serializable data class Page(val batches: List<Batch>, val more: Boolean)
    @Serializable private data class Ack(val cursor: Long)

    /** The mailbox answered [status]; 401 means this device's token no longer works (left, or household gone). */
    class MailboxException(val status: Int) : Exception("Household mailbox answered $status") {
        /** Worth retrying later: rate limits, quotas that reset, server trouble. */
        val retryable get() = status == 429 || status >= 500
    }

    private val prefs = context.getSharedPreferences("household", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val http by lazy {
        HttpClient(OkHttp) { install(HttpTimeout) { connectTimeoutMillis = 15_000; requestTimeoutMillis = 30_000 } }
    }

    private val _url = MutableStateFlow(prefs.getString(KEY_URL, null) ?: DEFAULT_URL)

    /** Empty until a mailbox is configured. Every phone in a household must use the same one. */
    val url: StateFlow<String> = _url.asStateFlow()

    /** Switches mailbox (e.g. a self-hosted one). Only before pairing: a household lives on one mailbox. */
    fun setUrl(input: String) {
        val normalized = normalizeUrl(input, allowHttp = BuildConfig.DEBUG) ?: throw IllegalArgumentException("Use an https:// address")
        prefs.edit { if (normalized == DEFAULT_URL) remove(KEY_URL) else putString(KEY_URL, normalized) }
        _url.value = normalized
    }

    private val base: String get() = _url.value.ifEmpty { throw MailboxException(0) }

    suspend fun challenge(): Challenge = json.decodeFromString(http.post("$base/hh/challenge").checked().bodyAsText())

    suspend fun create(householdId: String, challenge: String, devices: List<Device>) {
        http.post("$base/hh") { jsonBody(json.encodeToString(Create.serializer(), Create(householdId, challenge, devices))) }.checked()
    }

    /** Uploads one envelope, framed and padded to a bucket. */
    suspend fun put(householdId: String, token: String, epoch: Long, envelope: ByteArray) {
        http.put("$base/hh/$householdId/batch") {
            auth(token)
            header("X-Epoch", epoch.toString())
            contentType(ContentType.Application.OctetStream)
            setBody(MailboxFrame.pad(envelope))
        }.checked()
    }

    /** Other devices' batches after [after], oldest first. */
    suspend fun fetch(householdId: String, token: String, after: Long): Page =
        json.decodeFromString(http.get("$base/hh/$householdId/batch") { auth(token); parameter("after", after) }.checked().bodyAsText())

    suspend fun ack(householdId: String, token: String, cursor: Long) {
        http.post("$base/hh/$householdId/ack") { auth(token); jsonBody(json.encodeToString(Ack.serializer(), Ack(cursor))) }.checked()
    }

    /** This device leaves; its token stops working. The last one out deletes the household. */
    suspend fun leave(householdId: String, token: String) {
        http.delete("$base/hh/$householdId/device") { auth(token) }.checked()
    }

    private fun HttpRequestBuilder.auth(token: String) = header(HttpHeaders.Authorization, "Bearer $token")

    private fun HttpRequestBuilder.jsonBody(text: String) {
        contentType(ContentType.Application.Json)
        setBody(text)
    }

    private fun HttpResponse.checked(): HttpResponse {
        if (!status.isSuccess()) throw MailboxException(status.value)
        return this
    }

    companion object {
        /** Debug builds talk to a local `wrangler dev` (the emulator's host loopback); release has none deployed yet. */
        val DEFAULT_URL: String = BuildConfig.HOUSEHOLD_RELAY_URL
        private const val KEY_URL = "mailbox_url"

        /** `scheme://host[:port][/path]` without a trailing slash or credentials; https only, plus http when [allowHttp]. */
        fun normalizeUrl(input: String, allowHttp: Boolean): String? {
            val u = input.trim().removeSuffix("/")
            val uri = runCatching { java.net.URI(u) }.getOrNull() ?: return null
            val okScheme = uri.scheme == "https" || (allowHttp && uri.scheme == "http")
            return u.takeIf { okScheme && !uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null }
        }

        /** A fresh bearer token: 32 random bytes, base64url (43 characters). */
        fun newToken(): String = b64(HouseholdCrypto.randomBytes(32))

        /** What the mailbox stores instead of the token: lowercase hex SHA-256 of its text. */
        fun tokenHash(token: String): String = HouseholdCrypto.sha256(token.toByteArray(Charsets.US_ASCII)).toHex()

        /** X.509 SubjectPublicKeyInfo of a 65-byte P-256 point, as the mailbox takes keys. */
        fun spki(point: ByteArray): ByteArray = HouseholdCrypto.decodePoint(point).encoded

        /** The mailbox's device id: the first 32 hex characters of SHA-256 over the SPKI bytes. */
        fun deviceId(point: ByteArray): String = HouseholdCrypto.sha256(spki(point)).toHex().take(32)

        /**
         * The bytes every device signs at registration: the purpose line, the household, the challenge and
         * one sorted `<deviceId> <tokenHash>` line per device, joined by `\n`.
         */
        fun roster(householdId: String, challenge: String, devices: List<Pair<String, String>>): ByteArray =
            (listOf("pennywise-household-register-v1", householdId, challenge) + devices.map { "${it.first} ${it.second}" }.sorted())
                .joinToString("\n").toByteArray(Charsets.UTF_8)
    }
}

/**
 * The mailbox takes only bodies of exactly 1, 4, 16, 64 or 256 KiB, so its size says
 * little. An envelope goes up as `u32(len) || envelope || zero padding`.
 */
internal object MailboxFrame {
    private val BUCKETS = listOf(1, 4, 16, 64, 256).map { it * 1024 }

    fun pad(envelope: ByteArray): ByteArray {
        val size = BUCKETS.firstOrNull { it >= envelope.size + 4 } ?: throw IllegalArgumentException("envelope too large; split it")
        return canonical { bytes(envelope) }.copyOf(size)
    }

    fun unpad(frame: ByteArray): ByteArray {
        if (frame.size !in BUCKETS) reject("frame not a bucket size")
        return CanonicalReader(frame).bytes()
    }
}
