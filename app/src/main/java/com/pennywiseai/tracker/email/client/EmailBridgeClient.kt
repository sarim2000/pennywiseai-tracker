package com.pennywiseai.tracker.email.client

import com.pennywiseai.tracker.email.model.EmailFetchBatch
import com.pennywiseai.tracker.email.model.EmailSourceChannel
import com.pennywiseai.tracker.email.model.FetchedEmail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

/**
 * HTTP client for a self-hosted Email Bridge (`email-bridge/` in the repo, e.g., on an
 * Oracle Cloud VM or homelab holding 24x7 IMAP IDLE and exposing an HTTPS pull API).
 */
@Singleton
class EmailBridgeClient @Inject constructor(
    private val okHttpClient: OkHttpClient
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun testHealth(baseUrl: String, bearerToken: String?): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val normalized = validateAndNormalizeUrl(baseUrl)
            val request = Request.Builder()
                .url("$normalized/v1/health")
                .applyAuth(bearerToken)
                .get()
                .build()
            okHttpClient.newCall(request).execute().use { res ->
                val body = res.body.string()
                if (!res.isSuccessful) {
                    throw IllegalStateException("Email Bridge health check failed (${res.code})")
                }
                body.ifBlank { "OK" }
            }
        }
    }

    suspend fun fetchMessages(
        baseUrl: String,
        bearerToken: String?,
        sinceCursor: String?
    ): Result<EmailFetchBatch> = withContext(Dispatchers.IO) {
        val urlSuffix = if (!sinceCursor.isNullOrBlank()) {
            "?since=${URLEncoder.encode(sinceCursor, "UTF-8")}"
        } else {
            ""
        }
        fetchFromEndpoint(baseUrl, bearerToken, urlSuffix, fallbackCursor = sinceCursor)
    }

    suspend fun rescanMessages(
        baseUrl: String,
        bearerToken: String?,
        sinceMillis: Long?,
        onProgress: suspend (processed: Int, total: Int) -> Unit = { _, _ -> }
    ): Result<EmailFetchBatch> = withContext(Dispatchers.IO) {
        val urlSuffix = if (sinceMillis != null) "?sinceMillis=$sinceMillis" else "?since=0"
        val result = fetchFromEndpoint(baseUrl, bearerToken, urlSuffix, fallbackCursor = null)
        result.onSuccess { batch ->
            onProgress(batch.emails.size, batch.emails.size)
        }
        result
    }

    private fun fetchFromEndpoint(
        baseUrl: String,
        bearerToken: String?,
        querySuffix: String,
        fallbackCursor: String?
    ): Result<EmailFetchBatch> = runCatching {
        val normalized = validateAndNormalizeUrl(baseUrl)
        val url = "$normalized/v1/messages$querySuffix"
        val request = Request.Builder()
            .url(url)
            .applyAuth(bearerToken)
            .get()
            .build()
        okHttpClient.newCall(request).execute().use { res ->
            val body = res.body.string()
            if (!res.isSuccessful) {
                throw IllegalStateException("Email Bridge fetch failed (${res.code})")
            }
            val dto = json.decodeFromString<BridgeMessagesResponseDto>(body)
            val nextCursor = dto.cursor?.takeIf { it.isNotBlank() } ?: fallbackCursor
            val emails = dto.messages.mapNotNull { item ->
                if (item.id.isBlank()) return@mapNotNull null
                FetchedEmail(
                    externalId = "bridge:${item.id}",
                    sourceChannel = EmailSourceChannel.EMAIL_BRIDGE,
                    sender = item.from,
                    subject = item.subject,
                    bodyText = item.textBody,
                    receivedAtMillis = item.receivedAtMillis ?: System.currentTimeMillis()
                )
            }
            EmailFetchBatch(
                emails = emails,
                nextCursor = nextCursor,
                resetOccurred = fallbackCursor == null
            )
        }
    }

    suspend fun ackMessages(
        baseUrl: String,
        bearerToken: String?,
        upToCursor: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val normalized = validateAndNormalizeUrl(baseUrl)
            val payload = json.encodeToString(BridgeAckRequestDto(upToCursor))
            val request = Request.Builder()
                .url("$normalized/v1/messages/ack")
                .applyAuth(bearerToken)
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            okHttpClient.newCall(request).execute().use { res ->
                if (!res.isSuccessful) {
                    throw IllegalStateException("Email Bridge ack failed (${res.code})")
                }
            }
        }
    }

    private fun Request.Builder.applyAuth(bearerToken: String?): Request.Builder {
        if (!bearerToken.isNullOrBlank()) {
            header("Authorization", "Bearer ${bearerToken.trim()}")
        }
        return this
    }

    @Serializable
    private data class BridgeMessagesResponseDto(
        val cursor: String? = null,
        val messages: List<BridgeMessageDto> = emptyList()
    )

    @Serializable
    private data class BridgeMessageDto(
        val id: String = "",
        val from: String = "",
        val subject: String = "",
        val receivedAtMillis: Long? = null,
        val textBody: String = ""
    )

    @Serializable
    private data class BridgeAckRequestDto(
        val upToCursor: String
    )

    companion object {
        internal fun validateAndNormalizeUrl(rawUrl: String): String {
            val trimmed = rawUrl.trim().trimEnd('/')
            require(trimmed.isNotBlank()) { "Email Bridge URL is required" }
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase()
            val host = uri.host?.lowercase().orEmpty()
            require(scheme == "https" || (scheme == "http" && isLocalOrPrivateHost(host))) {
                "Email Bridge URL must use https:// (http:// is allowed only for localhost or local network hosts)"
            }
            return trimmed
        }

        private fun isLocalOrPrivateHost(host: String): Boolean {
            return host == "localhost" ||
                host == "127.0.0.1" ||
                host == "10.0.2.2" ||
                host.startsWith("192.168.") ||
                host.startsWith("10.") ||
                host.startsWith("100.")
        }
    }
}
