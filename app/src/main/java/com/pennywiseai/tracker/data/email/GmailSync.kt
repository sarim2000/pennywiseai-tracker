package com.pennywiseai.tracker.data.email

import android.content.Context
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
import io.ktor.client.plugins.ResponseException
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
    private val source: GmailSource,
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
    private val retryKey = stringSetPreferencesKey("retry")
    private val refusedKey = booleanPreferencesKey("refused")
    private val unverifiedKey = stringSetPreferencesKey("unverified") // ids: a mail read twice counts once

    /** Emails done and found in the run under way; null when none is. */
    data class Progress(val done: Int, val total: Int)

    /** The last finished run, for Settings: which account, when, and what came of it. */
    data class Status(val account: String?, val checkedAt: Long?, val error: String?, val unverified: Int = 0, val needsReconnect: Boolean = false)

    private val _progress = MutableStateFlow<Progress?>(null)
    val progress = _progress.asStateFlow()

    val status = context.gmailSettings.data.map {
        Status(it[accountKey], it[checkedAtKey], it[errorKey], it[unverifiedKey].orEmpty().size, it[refusedKey] == true)
    }

    // The 15-minute job and the on-open run can overlap; one at a time.
    private val running = Mutex()

    /** Connects with an app password ([connect]) rather than a Google sign-in ([authorize]). */
    val usesAppPassword: Boolean get() = source.usesAppPassword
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

    suspend fun authorize(): GmailAuthResult = source.authorize()

    /**
     * Checks the app password and keeps it if it works. True in the pair's second when reading was
     * already on for this [address] and just goes on; if not, [start] has to be called.
     */
    suspend fun connect(address: String, password: String): Pair<AppPasswordResult, Boolean> = running.withLock {
        val result = source.connect(address, password)
        if (result != AppPasswordResult.CONNECTED) return result to false
        val settings = context.gmailSettings.data.first()
        val resumes = settings[enabledKey] == true && settings[accountKey].equals(address.trim(), ignoreCase = true)
        if (resumes) context.gmailSettings.edit { it.remove(refusedKey); it.remove(errorKey) }
        result to resumes
    }

    /** Turns reading on; the first check looks back [backDays] days (0: only mail from now on). */
    suspend fun start(backDays: Int) {
        emailDerived.markUsed()
        val from = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(backDays.toLong())
        context.gmailSettings.edit {
            it[enabledKey] = true
            it[lastSyncKey] = from
            it[notBeforeKey] = from
            it.remove(retryKey)
            it.remove(accountKey)
            it.remove(refusedKey)
            it.remove(errorKey)
        }
    }

    suspend fun disconnect() {
        source.disconnect()
        context.gmailSettings.edit {
            listOf(enabledKey, lastSyncKey, notBeforeKey, accountKey, checkedAtKey, errorKey, pendingSendersKey, retryKey, unverifiedKey, refusedKey).forEach { key -> it.remove(key) }
        }
    }

    suspend fun sync() = running.withLock {
        if (!enabled.first()) return@withLock
        emailDerived.markUsed() // turned on by a build that didn't mark it yet
        // An app password Gmail turned down: knocking again every 15 minutes could get the account locked.
        if (context.gmailSettings.data.first()[refusedKey] == true) return@withLock
        try {
            source.read(::run)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            context.gmailSettings.edit {
                it[checkedAtKey] = System.currentTimeMillis()
                if (e is GmailStopped.Refused) {
                    it[errorKey] = "Gmail refused access. Turn this off and on to reconnect"
                    if (source.usesAppPassword) it[refusedKey] = true
                } else {
                    it[errorKey] = describe(e)
                }
            }
            throw e
        } finally {
            _progress.value = null
        }
    }

    private suspend fun run(mailbox: GmailMailbox) {
        val startedAt = System.currentTimeMillis()
        val settings = context.gmailSettings.data.first()
        val lastSync = settings[lastSyncKey]
        val custom = settings[customSendersKey].orEmpty()
        // Overlap the last run: Gmail can index a mail late. Re-reads are dropped as duplicates.
        // Never past the start the user chose: "Only new emails" means none from before.
        val since = lastSync?.minus(OVERLAP_MS)?.coerceAtLeast(settings[notBeforeKey] ?: 0) ?: (startedAt - BACKFILL_MS)

        // Senders added since the last run: their past mail too, without re-reading everyone else's.
        val pending = settings[pendingSendersKey].orEmpty().intersect(custom)
        val account = settings[accountKey] ?: mailbox.address()
        val new = mailbox.listIds(BankEmailSenders.query(since / 1000, custom)).asReversed() // oldest first, so balances land in order
        val past = if (pending.isEmpty()) emptyList() else mailbox.listIds(BankEmailSenders.query((startedAt - BACKFILL_MS) / 1000, pending, builtIn = false)).asReversed()
        // What failed before, by id, with when it first did.
        val retry = settings[retryKey].orEmpty().associateTo(mutableMapOf()) { it.substringBefore(' ') to it.substringAfter(' ').toLong() }
        // Only the new ones, read in order, move the resume point: the others say nothing about what's left.
        val inOrder = new.toSet() - retry.keys
        val ids = (retry.keys + (past - inOrder) + inOrder).distinct()
        var done = 0
        var unfetched = 0
        var whyUnfetched: String? = null
        var unsaved = 0
        _progress.value = Progress(0, ids.size)
        // Fetched a batch at a time in parallel, booked one by one in order. Each batch moves the
        // resume point on, so a run Android stops part way (10 minutes at most) picks up from there.
        // An email that fails is remembered by its id, so only that one is read again.
        for (batch in ids.chunked(BATCH)) {
            val mails = coroutineScope { batch.map { id -> async { runCatching { mailbox.message(id) } } }.awaitAll() }
            for ((id, fetched) in batch.zip(mails)) {
                val error = fetched.exceptionOrNull()
                val finished = when {
                    error == null -> fetched.getOrNull()?.let { mail -> tryBook(mail, custom).also { if (!it) unsaved++ } } ?: true // deleted since it was listed
                    error is CancellationException || error is GmailStopped -> throw error
                    else -> {
                        Log.w(TAG, "Fetch failed", error)
                        unfetched++
                        whyUnfetched = whyUnfetched ?: describe(error)
                        false
                    }
                }
                // One that keeps failing is given up on, not read every 15 minutes for good.
                if (finished || startedAt - (retry[id] ?: startedAt) > GIVE_UP_MS) retry.remove(id) else retry.putIfAbsent(id, startedAt)
                _progress.value = Progress(++done, ids.size)
            }
            val readTo = batch.zip(mails).mapNotNull { (id, mail) -> mail.getOrNull()?.receivedAtMillis?.takeIf { id in inOrder } }.maxOrNull()
            context.gmailSettings.edit {
                it[retryKey] = retry.mapTo(mutableSetOf()) { (id, since) -> "$id $since" }
                if (readTo != null) it[lastSyncKey] = readTo
            }
        }
        context.gmailSettings.edit {
            it[lastSyncKey] = startedAt
            it[accountKey] = account
            it[checkedAtKey] = System.currentTimeMillis()
            it[pendingSendersKey] = it[pendingSendersKey].orEmpty() - pending
            when {
                unfetched > 0 -> it[errorKey] = "$unfetched of ${ids.size} emails didn't download ($whyUnfetched); trying again next check"
                unsaved > 0 -> it[errorKey] = "$unsaved of ${ids.size} emails couldn't be saved; trying again next check"
                else -> it.remove(errorKey)
            }
        }
    }

    /** One bad email doesn't stop the run. False when it has to be read again, whatever went wrong. */
    private suspend fun tryBook(mail: GmailMessage, custom: Set<String>): Boolean = try {
        book(mail, custom)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Email not saved", e)
        false
    }

    private fun describe(e: Throwable): String =
        (e as? ResponseException)?.let { "Gmail answered ${it.response.status.value}" } ?: (e as? GmailStopped)?.message ?: e.javaClass.simpleName

    /** Books [mail] as a transaction, or offers it in Unrecognized. False when it couldn't be saved and has to be read again. */
    private suspend fun book(mail: GmailMessage, custom: Set<String>): Boolean {
        val alias = BankEmailSenders.aliasFor(mail.from, custom) ?: return true
        val proof = mail.senderProof
        // Anyone can write a bank's address in From. Banks' real mail always passes Gmail's check.
        if (proof == SenderProof.FAIL || (alias in BankEmailSenders.aliases && proof != SenderProof.PASS)) {
            context.gmailSettings.edit {
                val seen = it[unverifiedKey].orEmpty()
                if (seen.size < MAX_UNVERIFIED) it[unverifiedKey] = seen + mail.id
            }
            return true
        }
        val body = mail.text(::htmlToText) ?: return true
        if (BuildConfig.DEBUG) Log.d(TAG, "[$alias] $body") // debug builds only: collecting formats
        if (alias in BankEmailSenders.askFirstAliases) {
            suggestions.offer(alias, body, mail.receivedAtMillis, verified = true)
            return true
        }
        val result = processor.processAndSaveTransaction(alias, body, mail.receivedAtMillis)
        if (result.success) return true
        if (result.failed) return false
        if (processor.saveBalanceAlert(alias, body, mail.receivedAtMillis)) return true // a balance-only alert: the account's balance moves, nothing to book
        Log.d(TAG, "Email skipped: ${result.reason}")
        // No parser read it: offer it like a tracked app's message, in Unrecognized, where the
        // user can add it or teach its shape. Built-in banks too: an email format the parser
        // hasn't seen would otherwise vanish. Only mail that reads as a payment is listed.
        if (!result.intentionallySkipped && !result.blockedByRule) {
            suggestions.offer(alias, body, mail.receivedAtMillis, verified = proof == SenderProof.PASS)
        }
        return true
    }

    private fun htmlToText(html: String): String =
        HtmlCompat.fromHtml(html.replace(STYLE_OR_SCRIPT, ""), HtmlCompat.FROM_HTML_MODE_LEGACY).toString()

    companion object {
        private const val TAG = "GmailSync"
        private val OVERLAP_MS = TimeUnit.HOURS.toMillis(1)
        private val BACKFILL_MS = TimeUnit.DAYS.toMillis(90)
        private val GIVE_UP_MS = TimeUnit.DAYS.toMillis(7)
        private const val BATCH = 5
        private const val MAX_UNVERIFIED = 999
        private val STYLE_OR_SCRIPT = Regex("(?is)<(style|script)[^>]*>.*?</\\1>")
    }
}
