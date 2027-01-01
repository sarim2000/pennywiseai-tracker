package com.pennywiseai.tracker.data.email

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpRequestRetry
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.http.parameters
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

/** Gmail REST, called straight from the phone. Nothing passes through a PennyWise server. */
@Singleton
class GmailClient @Inject constructor() {
    private val client by lazy {
        HttpClient(OkHttp) {
            expectSuccess = true
            // Gmail caps how fast one account is read (429) and has bad moments (5xx): wait and try again.
            install(HttpRequestRetry) {
                retryOnServerErrors(maxRetries = 3)
                retryOnExceptionIf(maxRetries = 3) { _, cause -> cause is java.io.IOException }
                retryIf(maxRetries = 3) { _, response -> response.status.value == 429 }
                exponentialDelay()
            }
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        }
    }

    /** Ids of every message matching [query], newest first. */
    suspend fun listIds(token: String, query: String): List<String> {
        val ids = mutableListOf<String>()
        var page: String? = null
        do {
            val res: MessageList = client.get("$BASE/messages") {
                bearerAuth(token)
                parameter("q", query)
                parameter("maxResults", 500)
                page?.let { parameter("pageToken", it) }
            }.body()
            res.messages.mapTo(ids) { it.id }
            page = res.nextPageToken
        } while (page != null)
        return ids
    }

    suspend fun message(token: String, id: String): GmailMessage =
        client.get("$BASE/messages/$id") {
            bearerAuth(token)
            parameter("format", "full")
        }.body()

    /** The connected Gmail address, so Settings can show which account is read. */
    suspend fun address(token: String): String =
        client.get("$BASE/profile") { bearerAuth(token) }.body<Profile>().emailAddress

    /** Revokes the grant at Google, so disconnecting really cuts access. */
    suspend fun revoke(token: String) {
        client.submitForm("https://oauth2.googleapis.com/revoke", parameters { append("token", token) })
    }

    @Serializable
    data class MessageList(val messages: List<Ref> = emptyList(), val nextPageToken: String? = null)

    @Serializable
    data class Ref(val id: String)

    @Serializable
    data class Profile(val emailAddress: String = "")

    companion object {
        private const val BASE = "https://gmail.googleapis.com/gmail/v1/users/me"
    }
}

@Serializable
data class GmailMessage(val id: String, val internalDate: String = "0", val payload: Part = Part()) {
    @Serializable
    data class Part(
        val mimeType: String = "",
        val headers: List<Header> = emptyList(),
        val body: Body = Body(),
        val parts: List<Part> = emptyList(),
    )

    @Serializable
    data class Header(val name: String, val value: String)

    @Serializable
    data class Body(val data: String? = null)

    val from: String get() = header("From").orEmpty()

    /** Whether Gmail confirmed [from]. */
    val senderProof: SenderProof get() = SenderProof.of(header("Authentication-Results"), from)

    /** The first, topmost one. */
    private fun header(name: String) = payload.headers.firstOrNull { it.name.equals(name, ignoreCase = true) }?.value

    val receivedAtMillis: Long get() = internalDate.toLongOrNull() ?: 0L

    /**
     * The mail as one line of text, the shape the SMS parsers read: the plain part
     * if there is one, else the HTML part through [htmlToText].
     */
    fun text(htmlToText: (String) -> String): String? {
        val parts = generateSequence(listOf(payload)) { level -> level.flatMap { it.parts }.ifEmpty { null } }.flatten()
        fun firstOf(type: String) = parts.firstOrNull { it.mimeType == type && it.body.data != null }?.let(::decode)
        val text = firstOf("text/plain") ?: firstOf("text/html")?.let(htmlToText) ?: return null
        return text.replace(INVISIBLE, "").replace(WHITESPACE, " ").trim().ifEmpty { null }
    }

    /**
     * Gmail converts text to UTF-8 but leaves the bank's own charset in the header, so the header
     * is only used for bytes that aren't valid UTF-8.
     */
    private fun decode(part: Part): String {
        val bytes = Base64.getUrlDecoder().decode(part.body.data)
        return runCatching { bytes.decodeToString(throwOnInvalidSequence = true) }.getOrElse {
            val declared = part.headers.firstOrNull { it.name.equals("Content-Type", ignoreCase = true) }?.value
                ?.let { CHARSET.find(it)?.groupValues?.get(1) }
                ?.let { runCatching { charset(it) }.getOrNull() }
            String(bytes, declared ?: Charsets.UTF_8)
        }
    }

    private companion object {
        val WHITESPACE = Regex("[\\s\\u00A0]+")
        val CHARSET = Regex("""charset="?([^";\s]+)""", RegexOption.IGNORE_CASE)
        // Preheader padding and zero-width marks mail templates hide in the text, and the box HTML images turn into.
        val INVISIBLE = Regex("[\\u00AD\\u034F\\u200B-\\u200F\\u2060\\uFEFF\\uFFFC]")
    }
}
