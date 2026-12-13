package com.pennywiseai.tracker.email.client

import com.pennywiseai.tracker.email.model.EmailSourceChannel
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EmailBridgeClientTest {

    @Test
    fun `validateAndNormalizeUrl allows https and local http but rejects remote cleartext http`() {
        assertEquals(
            "https://email-bridge.example.com",
            EmailBridgeClient.validateAndNormalizeUrl("https://email-bridge.example.com/")
        )
        assertEquals(
            "http://100.64.1.5:8080",
            EmailBridgeClient.validateAndNormalizeUrl("http://100.64.1.5:8080/")
        )
        val err = runCatching { EmailBridgeClient.validateAndNormalizeUrl("http://public.example.com") }
        assertTrue(err.isFailure)
    }

    @Test
    fun `fetchMessages sends bearer token and parses cursor and messages`() = runBlocking {
        var seenAuth: String? = null
        var seenUrl: String? = null
        val okHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                seenAuth = req.header("Authorization")
                seenUrl = req.url.toString()
                val json = """
                    {
                      "cursor": "cur-2",
                      "messages": [
                        {
                          "id": "r1",
                          "from": "alerts@bank.example",
                          "subject": "UPI Debit",
                          "receivedAtMillis": 1733400001000,
                          "textBody": "Debited Rs 250"
                        }
                      ]
                    }
                """.trimIndent()
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(json.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        val client = EmailBridgeClient(okHttp)
        val batch = client.fetchMessages("https://email-bridge.example.com", "secret-tok", "cur-1").getOrThrow()

        assertEquals("Bearer secret-tok", seenAuth)
        assertEquals("https://email-bridge.example.com/v1/messages?since=cur-1", seenUrl)
        assertEquals("cur-2", batch.nextCursor)
        assertEquals(1, batch.emails.size)
        assertEquals("bridge:r1", batch.emails.first().externalId)
        assertEquals(EmailSourceChannel.EMAIL_BRIDGE, batch.emails.first().sourceChannel)
    }
}
