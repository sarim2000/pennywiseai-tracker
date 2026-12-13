package com.pennywiseai.tracker.email.client

import com.pennywiseai.tracker.backup.cloud.googledrive.GoogleDriveOAuthManager
import com.pennywiseai.tracker.email.model.EmailSourceChannel
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class GmailApiClientTest {

    private fun clientWithResponder(
        oAuthManager: GoogleDriveOAuthManager,
        handler: (String, String?) -> Pair<Int, String>
    ): GmailApiClient {
        val okHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val (code, body) = handler(req.url.toString(), req.header("Authorization"))
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code in 200..299) "OK" else "ERR")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()
        return GmailApiClient(oAuthManager, okHttp, "https://gmail.test/users/me")
    }

    @Test
    fun `baseline sync fetches profile, lists messages, and decodes Base64URL plain body`() = runBlocking {
        val oauth = mockk<GoogleDriveOAuthManager>()
        coEvery { oauth.getValidAccessToken(any(), any()) } returns "token-1"

        val encodedBody = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("Rs. 450 debited via card".toByteArray())
        val requestedUrls = mutableListOf<String>()

        val client = clientWithResponder(oauth) { url, auth ->
            assertEquals("Bearer token-1", auth)
            requestedUrls.add(url)
            when {
                url.endsWith("/profile") -> 200 to """{"emailAddress":"user@example.com","historyId":"500"}"""
                url.contains("/messages?") -> 200 to """{"messages":[{"id":"m1"}]}"""
                url.contains("/messages/m1") -> 200 to """
                    {
                      "id": "m1",
                      "internalDate": "1733400000000",
                      "snippet": "fallback",
                      "payload": {
                        "mimeType": "multipart/alternative",
                        "headers": [
                          {"name": "From", "value": "HDFC Bank <alerts@hdfcbank.bank.in>"},
                          {"name": "Subject", "value": "Transaction Alert"}
                        ],
                        "parts": [
                          {"mimeType": "text/plain", "body": {"data": "$encodedBody"}}
                        ]
                      }
                    }
                """.trimIndent()
                else -> 404 to "{}"
            }
        }

        val batch = client.fetchNewMessages(lastHistoryId = null).getOrThrow()
        assertEquals("500", batch.nextCursor)
        assertFalse(batch.resetOccurred)
        assertEquals(1, batch.emails.size)
        val email = batch.emails.first()
        assertEquals("gmail:m1", email.externalId)
        assertEquals(EmailSourceChannel.GMAIL_OAUTH, email.sourceChannel)
        assertEquals("HDFC Bank <alerts@hdfcbank.bank.in>", email.sender)
        assertEquals("Transaction Alert", email.subject)
        assertEquals("Rs. 450 debited via card", email.bodyText)

        val listQueryUrl = requestedUrls.first { it.contains("/messages?") }
        assertTrue(listQueryUrl.contains("from%3Ahdfcbank"))
        assertFalse(listQueryUrl.endsWith("q=in%3Ainbox"))
    }

    @Test
    fun `incremental history sync filters by bank senders on server before fetching bodies`() = runBlocking {
        val oauth = mockk<GoogleDriveOAuthManager>()
        coEvery { oauth.getValidAccessToken(any(), any()) } returns "token-1"

        val encodedBody = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("Rs. 120.00 debited from account **4321".toByteArray())
        val requestedUrls = mutableListOf<String>()

        val client = clientWithResponder(oauth) { url, _ ->
            requestedUrls.add(url)
            when {
                url.contains("/history?") -> 200 to """
                    {
                      "historyId": "650",
                      "history": [
                        {"messagesAdded": [{"message": {"id": "m_other"}}, {"message": {"id": "m_bank"}}]}
                      ]
                    }
                """.trimIndent()
                url.contains("/messages?") -> 200 to """{"messages":[{"id":"m_bank"}]}"""
                url.contains("/messages/m_bank") -> 200 to """
                    {
                      "id": "m_bank",
                      "internalDate": "1733400001000",
                      "payload": {
                        "mimeType": "text/plain",
                        "headers": [
                          {"name": "From", "value": "alerts@hdfcbank.net"},
                          {"name": "Subject", "value": "Account update"}
                        ],
                        "body": {"data": "$encodedBody"}
                      }
                    }
                """.trimIndent()
                else -> 500 to "{}"
            }
        }

        val batch = client.fetchNewMessages(lastHistoryId = "500").getOrThrow()
        assertEquals("650", batch.nextCursor)
        assertEquals(1, batch.emails.size)
        assertEquals("gmail:m_bank", batch.emails.first().externalId)
        assertFalse(requestedUrls.any { it.contains("/messages/m_other") })
        assertTrue(requestedUrls.any { it.contains("/messages?") && it.contains("from%3Ahdfcbank") })
    }

    @Test
    fun `rescanMessages sends both sender filter and after epoch query`() = runBlocking {
        val oauth = mockk<GoogleDriveOAuthManager>()
        coEvery { oauth.getValidAccessToken(any(), any()) } returns "token-1"
        val requestedUrls = mutableListOf<String>()

        val client = clientWithResponder(oauth) { url, _ ->
            requestedUrls.add(url)
            when {
                url.endsWith("/profile") -> 200 to """{"emailAddress":"user@example.com","historyId":"700"}"""
                url.contains("/messages?") -> 200 to """{"messages":[]}"""
                else -> 500 to "{}"
            }
        }

        val batch = client.rescanMessages(sinceMillis = 1_733_000_000_000L).getOrThrow()
        assertTrue(batch.emails.isEmpty())
        val searchUrl = requestedUrls.first { it.contains("/messages?") }
        assertTrue(searchUrl.contains("from%3Ahdfcbank"))
        assertTrue(searchUrl.contains("after%3A1733000000"))
    }

    @Test
    fun `incremental history sync falls back cleanly on 404 expired historyId`() = runBlocking {
        val oauth = mockk<GoogleDriveOAuthManager>()
        coEvery { oauth.getValidAccessToken(any(), any()) } returns "token-1"

        val client = clientWithResponder(oauth) { url, _ ->
            when {
                url.contains("/history?") -> 404 to """{"error":{"code":404}}"""
                url.endsWith("/profile") -> 200 to """{"emailAddress":"user@example.com","historyId":"900"}"""
                url.contains("/messages?") -> 200 to """{"messages":[]}"""
                else -> 500 to "{}"
            }
        }

        val batch = client.fetchNewMessages(lastHistoryId = "100").getOrThrow()
        assertTrue(batch.resetOccurred)
        assertEquals("900", batch.nextCursor)
        assertTrue(batch.emails.isEmpty())
    }

    @Test
    fun `401 retries once with forceRefresh and 403 insufficient scope surfaces clear error`() = runBlocking {
        val oauth = mockk<GoogleDriveOAuthManager>()
        coEvery { oauth.getValidAccessToken(any(), false) } returns "stale-token"
        coEvery { oauth.getValidAccessToken(any(), true) } returns "fresh-token"

        val client = clientWithResponder(oauth) { _, auth ->
            if (auth == "Bearer stale-token") {
                401 to "{}"
            } else {
                403 to """{"error":{"message":"ACCESS_TOKEN_SCOPE_INSUFFICIENT"}}"""
            }
        }

        val res = client.fetchProfile()
        assertTrue(res.isFailure)
        assertTrue(res.exceptionOrNull()?.message?.contains("Gmail read permission not granted") == true)
        coVerify(exactly = 1) { oauth.getValidAccessToken(any(), true) }
    }
}
