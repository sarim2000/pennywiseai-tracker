package com.pennywiseai.tracker.data.email

import android.content.Context
import android.util.Log
import androidx.core.text.HtmlCompat
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pennywiseai.tracker.BuildConfig
import com.pennywiseai.tracker.data.manager.SmsTransactionProcessor
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

private val Context.gmailSettings by preferencesDataStore(name = "gmail_sync")

/**
 * Reads bank alert emails from Gmail on the phone and books them like SMS.
 * Only [BankEmailSenders] mail and senders the user added are fetched.
 */
@Singleton
class GmailSync @Inject constructor(
    @ApplicationContext private val context: Context,
    private val auth: GmailAuth,
    private val client: GmailClient,
    private val processor: SmsTransactionProcessor,
    private val suggestions: EmailSuggestions,
) {
    private val enabledKey = booleanPreferencesKey("enabled")
    private val lastSyncKey = longPreferencesKey("last_sync_ms")
    private val customSendersKey = stringSetPreferencesKey("custom_senders")

    val isAvailable: Boolean get() = auth.isAvailable
    val enabled = context.gmailSettings.data.map { it[enabledKey] == true }

    /** Senders the user added, each `name@domain` or `@domain`. */
    val customSenders = context.gmailSettings.data.map { it[customSendersKey].orEmpty().sorted() }

    /** False if [input] isn't an address or domain. The next sync looks back the full window, so the new sender's past mail comes in too. */
    suspend fun addSender(input: String): Boolean {
        val sender = BankEmailSenders.normalize(input) ?: return false
        context.gmailSettings.edit {
            it[customSendersKey] = it[customSendersKey].orEmpty() + sender
            it.remove(lastSyncKey)
        }
        return true
    }

    suspend fun removeSender(sender: String) {
        context.gmailSettings.edit { it[customSendersKey] = it[customSendersKey].orEmpty() - sender }
    }

    suspend fun authorize(): GmailAuthResult = auth.authorize()

    suspend fun setEnabled() {
        context.gmailSettings.edit { it[enabledKey] = true }
    }

    suspend fun disconnect() {
        (runCatching { auth.authorize() }.getOrNull() as? GmailAuthResult.Token)?.let { token ->
            runCatching { client.revoke(token.value) }.onFailure { Log.w(TAG, "Revoke failed", it) }
        }
        context.gmailSettings.edit { it.remove(enabledKey); it.remove(lastSyncKey) }
    }

    suspend fun sync() {
        if (!enabled.first()) return
        // Consent withdrawn at Google: stay quiet until the user reconnects in Settings.
        val token = (auth.authorize() as? GmailAuthResult.Token)?.value ?: return
        val startedAt = System.currentTimeMillis()
        val settings = context.gmailSettings.data.first()
        val lastSync = settings[lastSyncKey]
        val custom = settings[customSendersKey].orEmpty()
        // Overlap the last run: Gmail can index a mail late. Re-reads are dropped as duplicates.
        val since = lastSync?.minus(OVERLAP_MS) ?: (startedAt - BACKFILL_MS)

        val ids = client.listIds(token, BankEmailSenders.query(since / 1000, custom))
        for (id in ids.asReversed()) { // oldest first, so balances land in order
            val mail = client.message(token, id)
            val alias = BankEmailSenders.aliasFor(mail.from, custom) ?: continue
            val body = mail.text(::htmlToText) ?: continue
            if (BuildConfig.DEBUG) Log.d(TAG, "[$alias] $body") // debug builds only: collecting formats
            val result = processor.processAndSaveTransaction(alias, body, mail.receivedAtMillis)
            if (!result.success) Log.d(TAG, "Email skipped: ${result.reason}")
            // No parser read it: offer it like a tracked app's message, in Unrecognized,
            // where the user can add it or teach its shape.
            if (!result.success && !result.intentionallySkipped && !result.blockedByRule && !result.failed) {
                suggestions.offer(
                    alias, body, mail.receivedAtMillis,
                    // A built-in bank's parser turned it down (an OTP, a promo): it knows that sender better.
                    tracked = alias !in BankEmailSenders.aliases
                )
            }
        }
        context.gmailSettings.edit { it[lastSyncKey] = startedAt }
    }

    private fun htmlToText(html: String): String =
        HtmlCompat.fromHtml(html.replace(STYLE_OR_SCRIPT, ""), HtmlCompat.FROM_HTML_MODE_LEGACY).toString()

    companion object {
        private const val TAG = "GmailSync"
        private val OVERLAP_MS = TimeUnit.HOURS.toMillis(1)
        private val BACKFILL_MS = TimeUnit.DAYS.toMillis(90)
        private val STYLE_OR_SCRIPT = Regex("(?is)<(style|script)[^>]*>.*?</\\1>")
    }
}
