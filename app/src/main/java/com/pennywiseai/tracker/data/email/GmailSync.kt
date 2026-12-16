package com.pennywiseai.tracker.data.email

import android.content.Context
import android.util.Log
import androidx.core.text.HtmlCompat
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pennywiseai.tracker.BuildConfig
import com.pennywiseai.tracker.data.manager.SmsTransactionProcessor
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

private val Context.gmailSettings by preferencesDataStore(name = "gmail_sync")

/**
 * Reads bank alert emails from Gmail on the phone and books them like SMS.
 * Only [BankEmailSenders] mail is fetched; only the parsed transaction is kept.
 */
@Singleton
class GmailSync @Inject constructor(
    @ApplicationContext private val context: Context,
    private val auth: GmailAuth,
    private val client: GmailClient,
    private val processor: SmsTransactionProcessor,
) {
    private val enabledKey = booleanPreferencesKey("enabled")
    private val lastSyncKey = longPreferencesKey("last_sync_ms")
    private val work = WorkManager.getInstance(context)

    val isAvailable: Boolean get() = auth.isAvailable
    val enabled = context.gmailSettings.data.map { it[enabledKey] == true }

    suspend fun authorize(): GmailAuthResult = auth.authorize()

    suspend fun connect() {
        context.gmailSettings.edit { it[enabledKey] = true }
        work.enqueueUniquePeriodicWork(
            PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<GmailSyncWorker>(15, TimeUnit.MINUTES).setConstraints(online).build()
        )
        syncSoon()
    }

    suspend fun disconnect() {
        (runCatching { auth.authorize() }.getOrNull() as? GmailAuthResult.Token)?.let { token ->
            runCatching { client.revoke(token.value) }.onFailure { Log.w(TAG, "Revoke failed", it) }
        }
        context.gmailSettings.edit { it.remove(enabledKey); it.remove(lastSyncKey) }
        work.cancelUniqueWork(PERIODIC)
        work.cancelUniqueWork(ONE_SHOT)
    }

    /** Opening the app is when fresh data matters; the periodic job is only the safety net. */
    suspend fun syncSoon() {
        if (!enabled.first()) return
        work.enqueueUniqueWork(
            ONE_SHOT, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<GmailSyncWorker>().setConstraints(online).build()
        )
    }

    internal suspend fun sync() {
        if (!enabled.first()) return
        // Consent withdrawn at Google: stay quiet until the user reconnects in Settings.
        val token = (auth.authorize() as? GmailAuthResult.Token)?.value ?: return
        val startedAt = System.currentTimeMillis()
        val lastSync = context.gmailSettings.data.first()[lastSyncKey]
        // Overlap the last run: Gmail can index a mail late. Re-reads are dropped as duplicates.
        val since = lastSync?.minus(OVERLAP_MS) ?: (startedAt - BACKFILL_MS)

        val ids = client.listIds(token, BankEmailSenders.query(since / 1000))
        for (id in ids.asReversed()) { // oldest first, so balances land in order
            val mail = client.message(token, id)
            val alias = BankEmailSenders.aliasFor(mail.from) ?: continue
            val body = mail.text(::htmlToText) ?: continue
            if (BuildConfig.DEBUG) Log.d(TAG, "[$alias] $body") // debug builds only: collecting formats
            val result = processor.processAndSaveTransaction(alias, body, mail.receivedAtMillis)
            if (!result.success) Log.d(TAG, "Email skipped: ${result.reason}")
        }
        context.gmailSettings.edit { it[lastSyncKey] = startedAt }
    }

    private fun htmlToText(html: String): String =
        HtmlCompat.fromHtml(html.replace(STYLE_OR_SCRIPT, ""), HtmlCompat.FROM_HTML_MODE_LEGACY).toString()

    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    companion object {
        private const val TAG = "GmailSync"
        private const val PERIODIC = "pennywise_gmail_periodic_sync"
        private const val ONE_SHOT = "pennywise_gmail_sync_now"
        private val OVERLAP_MS = TimeUnit.HOURS.toMillis(1)
        private val BACKFILL_MS = TimeUnit.DAYS.toMillis(90)
        private val STYLE_OR_SCRIPT = Regex("(?is)<(style|script)[^>]*>.*?</\\1>")
    }
}

@HiltWorker
class GmailSyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val gmailSync: GmailSync,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result = try {
        gmailSync.sync()
        Result.success()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("GmailSyncWorker", "Sync failed", e)
        if (runAttemptCount < 3) Result.retry() else Result.success()
    }
}
