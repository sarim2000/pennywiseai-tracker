package com.pennywiseai.tracker.data.email

import android.util.Log
import io.ktor.client.plugins.ClientRequestException
import io.ktor.http.HttpStatusCode
import javax.inject.Inject

/** Gmail's API with a Google sign-in. */
class ApiGmailSource @Inject constructor(
    private val auth: GmailAuth,
    private val client: GmailClient,
) : GmailSource {
    override val usesAppPassword = false

    override suspend fun authorize() = auth.authorize()

    // Consent withdrawn at Google: quiet until the user reconnects in Settings.
    private suspend fun token() = (auth.authorize() as? GmailAuthResult.Token)?.value

    override suspend fun read(block: suspend (GmailMailbox) -> Unit): Boolean {
        val token = token() ?: return false
        try {
            block(Mailbox(token))
        } catch (e: GmailStopped.Refused) {
            // A cached token that Google no longer takes (revoked, or expired early): drop it, get a new one, try once more.
            auth.forget(token)
            block(Mailbox(token() ?: throw e))
        }
        return true
    }

    override suspend fun disconnect() {
        val token = runCatching { token() }.getOrNull() ?: return
        runCatching { client.revoke(token) }.onFailure { Log.w("ApiGmailSource", "Revoke failed", it) }
        runCatching { auth.forget(token) }
    }

    private inner class Mailbox(private val token: String) : GmailMailbox {
        override suspend fun address() = refusedOn401 { client.address(token) }

        override suspend fun listIds(query: String) = refusedOn401 { client.listIds(token, query) }

        override suspend fun message(id: String) = refusedOn401 {
            try {
                client.message(token, id)
            } catch (e: ClientRequestException) {
                if (e.response.status == HttpStatusCode.NotFound) null else throw e
            }
        }

        private inline fun <T> refusedOn401(call: () -> T): T = try {
            call()
        } catch (e: ClientRequestException) {
            throw if (e.response.status == HttpStatusCode.Unauthorized) GmailStopped.Refused(e) else e
        }
    }
}
