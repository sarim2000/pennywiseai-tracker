package com.pennywiseai.tracker.data.email

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.okhttp.OkHttp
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

    /** Revokes the grant at Google, so disconnecting really cuts access. */
    suspend fun revoke(token: String) {
        client.submitForm("https://oauth2.googleapis.com/revoke", parameters { append("token", token) })
    }

    @Serializable
    data class MessageList(val messages: List<Ref> = emptyList(), val nextPageToken: String? = null)

    @Serializable
    data class Ref(val id: String)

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

    val from: String get() = payload.headers.firstOrNull { it.name.equals("From", ignoreCase = true) }?.value.orEmpty()

    val receivedAtMillis: Long get() = internalDate.toLongOrNull() ?: 0L

    /**
     * The mail as one line of text, the shape the SMS parsers read: the plain part
     * if there is one, else the HTML part through [htmlToText].
     */
    fun text(htmlToText: (String) -> String): String? {
        val parts = generateSequence(listOf(payload)) { level -> level.flatMap { it.parts }.ifEmpty { null } }.flatten()
        fun firstOf(type: String) = parts.firstOrNull { it.mimeType == type && it.body.data != null }?.body?.data?.let(::decode)
        val text = firstOf("text/plain") ?: firstOf("text/html")?.let(htmlToText) ?: return null
        return text.replace(WHITESPACE, " ").trim().ifEmpty { null }
    }

    private fun decode(data: String) = String(Base64.getUrlDecoder().decode(data), Charsets.UTF_8)

    private companion object {
        val WHITESPACE = Regex("\\s+")
    }
}
