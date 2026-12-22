package com.pennywiseai.tracker.data.email

import android.content.Context
import android.database.SQLException
import android.util.Log
import androidx.core.text.HtmlCompat
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pennywiseai.tracker.BuildConfig
import com.pennywiseai.tracker.data.manager.SmsTransactionProcessor
import dagger.hilt.android.qualifiers.ApplicationContext
import io.ktor.client.plugins.ClientRequestException
import io.ktor.client.plugins.ResponseException
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

internal val Context.gmailSettings by preferencesDataStore(name = "gmail_sync")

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
    private val emailDerived: EmailDerivedData,
) {
    private val enabledKey = booleanPreferencesKey("enabled")
    private val lastSyncKey = longPreferencesKey("last_sync_ms")
    private val notBeforeKey = longPreferencesKey("not_before_ms")
    private val customSendersKey = stringSetPreferencesKey("custom_senders")
    private val accountKey = stringPreferencesKey("account")
    private val checkedAtKey = longPreferencesKey("checked_at_ms")
    private val errorKey = stringPreferencesKey("last_error")
    private val pendingSendersKey = stringSetPreferencesKey("pending_senders")

    /** Emails done and found in the run under way; null when none is. */
    data class Progress(val done: Int, val total: Int)

    /** The last finished run, for Settings: which account, when, and what came of it. */
    data class Status(val account: String?, val checkedAt: Long?, val error: String?)

    private val _progress = MutableStateFlow<Progress?>(null)
    val progress = _progress.asStateFlow()

    val status = context.gmailSettings.data.map {
        Status(it[accountKey], it[checkedAtKey], it[errorKey])
    }

    // The 15-minute job and the on-open run can overlap; one at a time.
    private val running = Mutex()

    val isAvailable: Boolean get() = auth.isAvailable
    val enabled = context.gmailSettings.data.map { it[enabledKey] == true }

    /** Senders the user added, each `name@domain` or `@domain`. */
    val customSenders = context.gmailSettings.data.map { it[customSendersKey].orEmpty().sorted() }

    /** False if [input] isn't an address or domain. The next sync also reads the new sender's last 90 days. */
    suspend fun addSender(input: String): Boolean {
        val sender = BankEmailSenders.normalize(input) ?: return false
        context.gmailSettings.edit {
            it[customSendersKey] = it[customSendersKey].orEmpty() + sender
            it[pendingSendersKey] = it[pendingSendersKey].orEmpty() + sender
        }
        return true
    }

    suspend fun removeSender(sender: String) {
        context.gmailSettings.edit { it[customSendersKey] = it[customSendersKey].orEmpty() - sender }
    }

    suspend fun authorize(): GmailAuthResult = auth.authorize()

    /** Turns reading on; the first check looks back [backDays] days (0: only mail from now on). */
    suspend fun start(backDays: Int) {
        emailDerived.markUsed()
        val from = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(backDays.toLong())
        context.gmailSettings.edit {
            it[enabledKey] = true
            it[lastSyncKey] = from
            it[notBeforeKey] = from
        }
    }

    suspend fun disconnect() {
        (runCatching { auth.authorize() }.getOrNull() as? GmailAuthResult.Token)?.let { token ->
            runCatching { client.revoke(token.value) }.onFailure { Log.w(TAG, "Revoke failed", it) }
            runCatching { auth.forget(token.value) }
        }
        context.gmailSettings.edit {
            listOf(enabledKey, lastSyncKey, notBeforeKey, accountKey, checkedAtKey, errorKey, pendingSendersKey).forEach { key -> it.remove(key) }
        }
    }

    suspend fun sync() = running.withLock {
        if (!enabled.first()) return@withLock
        emailDerived.markUsed() // turned on by a build that didn't mark it yet
        // Consent withdrawn at Google: stay quiet until the user reconnects in Settings.
        val token = (auth.authorize() as? GmailAuthResult.Token)?.value ?: return@withLock
        try {
            try {
                run(token)
            } catch (e: ClientRequestException) {
                if (!e.isUnauthorized()) throw e
                // A cached token that Google no longer takes (revoked, or expired early): drop it, get a new one, try once more.
                auth.forget(token)
                run((auth.authorize() as? GmailAuthResult.Token)?.value ?: throw e)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            context.gmailSettings.edit {
                it[checkedAtKey] = System.currentTimeMillis()
                it[errorKey] = when {
                    e.isUnauthorized() ->
                        "Gmail refused access. Turn this off and on to reconnect"
                    else -> describe(e)
                }
            }
            throw e
        } finally {
            _progress.value = null
        }
    }

    private suspend fun run(token: String) {
        val startedAt = System.currentTimeMillis()
        val settings = context.gmailSettings.data.first()
        val lastSync = settings[lastSyncKey]
        val custom = settings[customSendersKey].orEmpty()
        // Overlap the last run: Gmail can index a mail late. Re-reads are dropped as duplicates.
        // Never past the start the user chose: "Only new emails" means none from before.
        val since = lastSync?.minus(OVERLAP_MS)?.coerceAtLeast(settings[notBeforeKey] ?: 0) ?: (startedAt - BACKFILL_MS)

        // Senders added since the last run: their past mail too, without re-reading everyone else's.
        val pending = settings[pendingSendersKey].orEmpty().intersect(custom)
        val account = client.address(token)
        val listed = client.listIds(token, BankEmailSenders.query(since / 1000, custom)) +
            if (pending.isEmpty()) emptyList() else client.listIds(token, BankEmailSenders.query((startedAt - BACKFILL_MS) / 1000, pending, builtIn = false))
        val ids = listed.distinct().asReversed() // oldest first, so balances land in order
        var done = 0
        var unfetched = 0
        var whyUnfetched: String? = null
        var unsaved = 0
        var intact = true // every email so far fetched and saved; past a failure the resume point stays put, so it's tried again
        _progress.value = Progress(0, ids.size)
        // Fetched a batch at a time in parallel, booked one by one in order. Each batch moves the
        // resume point on, so a run Android stops part way (10 minutes at most) picks up from there.
        for (batch in ids.chunked(BATCH)) {
            val mails = coroutineScope { batch.map { id -> async { runCatching { client.message(token, id) } } }.awaitAll() }
            for (fetched in mails) {
                val mail = fetched.getOrElse { if (it is CancellationException || it.isUnauthorized()) throw it; Log.w(TAG, "Fetch failed", it); unfetched++; whyUnfetched = whyUnfetched ?: describe(it); null }
                // One bad email is skipped, not the whole run.
                if (mail != null) {
                    try {
                        if (!book(mail, custom)) unsaved++
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: SQLException) {
                        Log.w(TAG, "Email not saved", e)
                        unsaved++
                    } catch (e: Exception) {
                        Log.w(TAG, "Email failed", e)
                    }
                }
                _progress.value = Progress(++done, ids.size)
            }
            intact = intact && unsaved == 0 && mails.all { it.isSuccess }
            if (intact) mails.last().getOrNull()?.receivedAtMillis?.let { at -> context.gmailSettings.edit { it[lastSyncKey] = at } }
        }
        context.gmailSettings.edit {
            if (intact) it[lastSyncKey] = startedAt
            it[accountKey] = account
            it[checkedAtKey] = System.currentTimeMillis()
            if (intact) it[pendingSendersKey] = it[pendingSendersKey].orEmpty() - pending
            when {
                unfetched > 0 -> it[errorKey] = "$unfetched of ${ids.size} emails didn't download ($whyUnfetched); trying again next check"
                unsaved > 0 -> it[errorKey] = "$unsaved of ${ids.size} emails couldn't be saved; trying again next check"
                else -> it.remove(errorKey)
            }
        }
    }

    private fun Throwable.isUnauthorized() = this is ClientRequestException && response.status == HttpStatusCode.Unauthorized

    private fun describe(e: Throwable): String =
        (e as? ResponseException)?.let { "Gmail answered ${it.response.status.value}" } ?: e.javaClass.simpleName

    /** Books [mail] as a transaction, or offers it in Unrecognized. False when it couldn't be saved and has to be read again. */
    private suspend fun book(mail: GmailMessage, custom: Set<String>): Boolean {
        val alias = BankEmailSenders.aliasFor(mail.from, custom) ?: return true
        val body = mail.text(::htmlToText) ?: return true
        if (BuildConfig.DEBUG) Log.d(TAG, "[$alias] $body") // debug builds only: collecting formats
        val result = processor.processAndSaveTransaction(alias, body, mail.receivedAtMillis)
        if (result.success) return true
        if (result.failed) return false
        if (processor.saveBalanceAlert(alias, body, mail.receivedAtMillis)) return true // a balance-only alert: the account's balance moves, nothing to book
        Log.d(TAG, "Email skipped: ${result.reason}")
        // No parser read it: offer it like a tracked app's message, in Unrecognized, where the
        // user can add it or teach its shape. Built-in banks too: an email format the parser
        // hasn't seen would otherwise vanish. Only mail that reads as a payment is listed.
        if (!result.intentionallySkipped && !result.blockedByRule) {
            suggestions.offer(alias, body, mail.receivedAtMillis, tracked = true)
        }
        return true
    }

    private fun htmlToText(html: String): String =
        HtmlCompat.fromHtml(html.replace(STYLE_OR_SCRIPT, ""), HtmlCompat.FROM_HTML_MODE_LEGACY).toString()

    companion object {
        private const val TAG = "GmailSync"
        private val OVERLAP_MS = TimeUnit.HOURS.toMillis(1)
        private val BACKFILL_MS = TimeUnit.DAYS.toMillis(90)
        private const val BATCH = 5
        private val STYLE_OR_SCRIPT = Regex("(?is)<(style|script)[^>]*>.*?</\\1>")
    }
}
