package com.pennywiseai.tracker.worker

import android.content.Context
import android.os.Process
import android.os.Trace
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.*
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.core.TimeConstants
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.ledger.cashWallets
import com.pennywiseai.tracker.data.manager.SmsScanParamsCalculator
import com.pennywiseai.tracker.data.manager.SmsScanParamsInput
import com.pennywiseai.tracker.data.preferences.BankAccountMergeStore
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.preferences.ScanPreferences
import com.pennywiseai.tracker.data.repository.*
import com.pennywiseai.tracker.domain.repository.RuleRepository
import com.pennywiseai.tracker.domain.service.RuleEngine
import com.pennywiseai.tracker.utils.canReadSms
import com.pennywiseai.tracker.worker.smsscan.DeviceSmsMessageSource
import com.pennywiseai.tracker.worker.smsscan.ProcessingStats
import com.pennywiseai.tracker.worker.smsscan.ScanOutcomeRecorder
import com.pennywiseai.tracker.worker.smsscan.ScanRunContext
import com.pennywiseai.tracker.worker.smsscan.ScanTransactionWriter
import com.pennywiseai.tracker.worker.smsscan.ScannedSms
import com.pennywiseai.tracker.worker.smsscan.SmsScanClassifier
import com.pennywiseai.tracker.worker.smsscan.SmsScanCleanup
import com.pennywiseai.tracker.worker.smsscan.SmsScanPipeline
import com.pennywiseai.tracker.worker.smsscan.restoringAccountsAfterRebuild
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import java.time.LocalDateTime
import kotlin.system.measureTimeMillis

/**
 * Optimized SMS Worker — the WorkManager entry point for a scan. Prepares the run
 * (window, rebuild, caches), then runs [SmsScanPipeline]: parallel parse → sequential save.
 *
 * Architecture:
 * ┌────────────────────────────────────────────────────────────────────┐
 * │  SmsMessageSource   ──►  [feed]                                   │
 * │                               │                                   │
 * │              ┌────────────────┘  (N coroutines, Dispatchers.Default)│
 * │              ▼                                                    │
 * │        SmsScanClassifier  ──►  [results]                          │
 * │                                        │                          │
 * │              ┌─────────────────────────┘  (1 coroutine, Dispatchers.IO)│
 * │              ▼                                                    │
 * │        ScanTransactionWriter (DB save + balance update)           │
 * └────────────────────────────────────────────────────────────────────┘
 */
@HiltWorker
class OptimizedSmsReaderWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val transactionRepository: TransactionRepository,
    private val subscriptionRepository: SubscriptionRepository,
    private val accountBalanceRepository: AccountBalanceRepository,
    private val cardRepository: CardRepository,
    private val llmRepository: LlmRepository,
    private val merchantMappingRepository: MerchantMappingRepository,
    private val userPreferencesRepository: ScanPreferences,
    private val unrecognizedSmsRepository: UnrecognizedSmsRepository,
    private val ruleRepository: RuleRepository,
    private val database: com.pennywiseai.tracker.data.database.PennyWiseDatabase,
    private val ignoredAccountsStore: IgnoredAccountsStore,
    private val ruleEngine: RuleEngine,
    private val tagRepository: TagRepository,
    private val generateIncomeAutopayUseCase: com.pennywiseai.tracker.domain.usecase.GenerateIncomeAutopayUseCase,
    private val smsTransferLinker: com.pennywiseai.tracker.data.manager.SmsTransferLinker,
    private val cardBillMatcher: com.pennywiseai.tracker.data.manager.CardBillMatcher,
    taughtTemplatesStore: com.pennywiseai.tracker.data.preferences.TaughtTemplatesStore
) : CoroutineWorker(appContext, workerParams) {
    private val bankAccountMerges = BankAccountMergeStore(appContext)
    private val taughtTemplates = lazy {
        taughtTemplatesStore.all().groupBy { it.senderKey }
    }

    companion object {
        const val TAG                               = "OptimizedSmsReaderWorker"
        const val WORK_NAME                         = "optimized_sms_reader_work"
        const val INPUT_FORCE_RESYNC                = "input_force_resync"
        // Re-read the whole scan window without deleting anything: adds what an
        // earlier scan missed and keeps every edit (the gentle "scan again").
        const val INPUT_RESCAN_ALL                  = "input_rescan_all"
        /** Tags a rebuild ([INPUT_FORCE_RESYNC]), whose saved count isn't new rows. */
        const val TAG_REBUILD                       = "sms_rebuild"
        const val PROGRESS_TOTAL                    = "progress_total"
        const val PROGRESS_PROCESSED                = "progress_processed"
        const val PROGRESS_PARSED                   = "progress_parsed"
        const val PROGRESS_SAVED                    = "progress_saved"

        /** The final counts handed back on success — `progress` is gone by then. */
        fun completionData(total: Int, processed: Int, parsed: Int, saved: Int): Data = workDataOf(
            PROGRESS_TOTAL     to total,
            PROGRESS_PROCESSED to processed,
            PROGRESS_PARSED    to parsed,
            PROGRESS_SAVED     to saved
        )
        const val PROGRESS_BLOCKED                  = "progress_blocked"
        const val PROGRESS_TIME_ELAPSED             = "progress_time_elapsed"
        const val PROGRESS_ESTIMATED_TIME_REMAINING = "progress_estimated_time_remaining"
        const val PROGRESS_CURRENT_BATCH            = "progress_current_batch"
        const val PROGRESS_TOTAL_BATCHES            = "progress_total_batches"
        const val PROGRESS_MSG_PER_SEC              = "progress_msg_per_sec"
        const val PROGRESS_ETA_SECONDS              = "progress_eta_seconds"

        /** Everything the scan screens read while a scan runs. The value types are part of that contract. */
        internal fun progressData(stats: ProcessingStats): Data {
            val p   = stats.processed.get()
            val mps = stats.msgPerSec()
            val eta = stats.etaSec()
            return workDataOf(
                PROGRESS_TOTAL                    to stats.total,
                PROGRESS_PROCESSED                to p,
                PROGRESS_PARSED                   to stats.parsed.get(),
                PROGRESS_SAVED                    to stats.saved.get(),
                PROGRESS_BLOCKED                  to stats.blocked.get(),
                PROGRESS_TIME_ELAPSED             to stats.elapsedMs(),
                PROGRESS_ESTIMATED_TIME_REMAINING to (eta * TimeConstants.MILLIS_PER_SECOND),
                PROGRESS_ETA_SECONDS              to eta,
                PROGRESS_MSG_PER_SEC              to mps,
                PROGRESS_CURRENT_BATCH            to p,
                PROGRESS_TOTAL_BATCHES            to stats.total
            )
        }

        private const val NOTIFICATION_ID           = 9001

        fun buildProgressNotification(context: Context, processed: Int, total: Int): android.app.Notification {
            val channelId = "sms_scan_channel"
            // SDK_INT is always >= 26 for this project; NotificationChannel is always available
            val nm = context.getSystemService(android.app.NotificationManager::class.java)
            if (nm.getNotificationChannel(channelId) == null) {
                nm.createNotificationChannel(
                    android.app.NotificationChannel(channelId, context.getString(R.string.notif_sms_scan_channel_name), android.app.NotificationManager.IMPORTANCE_LOW)
                )
            }
            return androidx.core.app.NotificationCompat.Builder(context, channelId)
                .setSmallIcon(android.R.drawable.ic_popup_sync)
                .setContentTitle(context.getString(R.string.notif_sms_scan_title))
                .setContentText(if (total > 0) context.getString(R.string.notif_sms_scan_progress, processed, total) else context.getString(R.string.notif_sms_scan_reading))
                .setProgress(total, processed, total == 0)
                .setOngoing(true)
                .setSilent(true)
                .build()
        }
    }

    // ─── Expedited work ───────────────────────────────────────────────────────

    override suspend fun getForegroundInfo(): ForegroundInfo =
        ForegroundInfo(NOTIFICATION_ID, buildProgressNotification(applicationContext, 0, 0))

    // ─── Entry point ──────────────────────────────────────────────────────────

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_FOREGROUND)
        val recentSinceMillis = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000
        val recorder = ScanOutcomeRecorder(userPreferencesRepository)

        Trace.beginSection("SmsWorker.doWork")
        try {
            recorder.run(isStopped = { isStopped }) {
                // Without READ_SMS every inbox query fails. Read as "no messages", that would
                // record a success, move the incremental cursor past messages never read, and
                // let a rebuild delete rows it can't bring back. Fail before any of it.
                if (!applicationContext.canReadSms()) throw SecurityException("READ_SMS not granted")
                val forceResync = inputData.getBoolean(INPUT_FORCE_RESYNC, false)
                val rescanAll = inputData.getBoolean(INPUT_RESCAN_ALL, false)
                // A whole-window scan that didn't finish clean kept the cursor, but the cursor
                // only reaches back 3 days: read its window again, whoever starts this scan.
                val retryWindow = recorder.fullWindow
                Log.i(TAG, "Starting SMS worker (forceResync=$forceResync, rescanAll=$rescanAll, retryWindow=$retryWindow)")

                // The window is computed before any delete: a rebuild may only drop
                // rows it will re-read.
                val (scanStartTime, needsFullScan) = computeScanParams(forceResync || rescanAll || retryWindow)
                if (needsFullScan) recorder.markFullWindow()

                var rebuildStartedAt: LocalDateTime? = null
                // (sender, body) of the rows the rebuild deletes: re-created, they stay out of a trip.
                var rebuiltMessages: Set<Pair<String, String>> = emptySet()
                // Taken before a rebuild wipes the balance rows: a rule's target account must
                // still count as tracked while its own rows are being rebuilt.
                val trackedAccounts = accountBalanceRepository.getEveryLatestBalanceOnce()
                    .mapTo(HashSet()) { it.bankName to it.accountLast4 }
                val listedAccounts = accountBalanceRepository.getAllLatestBalancesOnce()
                    .mapTo(HashSet()) { it.bankName to it.accountLast4 }
                // Rows the scan saves; transfers among them move far accounts once it ends.
                val rowsToSettle = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
                // When the scan may move its cursor: saved only once those rows are settled.
                var cursorToPersist: Long? = null
                var accountsBeforeRebuild: Map<Pair<String, String>, AccountBalanceEntity> = emptyMap()
                var latestBeforeRebuild: List<AccountBalanceEntity> = emptyList()
                if (forceResync) {
                    rebuildStartedAt = LocalDateTime.now()
                    // What the rebuild's restore puts back, taken before anything is deleted.
                    latestBeforeRebuild = accountBalanceRepository.getEveryLatestBalanceOnce()
                    accountsBeforeRebuild = latestBeforeRebuild
                        .filter { it.accountType != null }
                        .associateBy { it.bankName to it.accountLast4 }
                }

                // From the first delete on, restore the rebuilt accounts however the scan ends.
                val (stats, totalTime) = restoringAccountsAfterRebuild(
                    accountBalanceRepository,
                    accountsBeforeRebuild.values,
                    latestBeforeRebuild,
                    rebuilt = rebuildStartedAt != null,
                ) {
                    if (forceResync) {
                        Trace.beginSection("clearDatabase")
                        try {
                            // Delete only what the inbox can rebuild (active SMS rows
                            // outside loans/groups); manual, imported, notification and
                            // deleted rows survive — nothing would bring them back. Re-parse uses
                            // transaction_hash UNIQUE + OnConflictStrategy.IGNORE, so
                            // surviving rows are not duplicated. Fixes #401.
                            //
                            // Order matters: drop the transactions FIRST, then run the
                            // companion balance-cleanup which decides orphan-status
                            // against the now-current transactions table. Without the
                            // companion, deleteAllBalances() would wipe balance entries
                            // for the preserved transactions and the re-parse would
                            // never regenerate them (hash collision short-circuits
                            // processBalanceUpdate), leaving gaps in the balance
                            // time-series.
                            // A row whose SMS is gone from the inbox would never come
                            // back, so only rows whose sender and body the inbox still holds are
                            // deleted (#1497). Read the same window the scan below reads.
                            val inboxMessages = HashMap<Pair<String, String>, Int>()
                            coroutineScope {
                                val feed = Channel<ScannedSms>(64)
                                launch {
                                    try {
                                        DeviceSmsMessageSource(applicationContext).streamTo(feed, scanStartTime) {}
                                    } finally {
                                        feed.close()
                                    }
                                }
                                for (sms in feed) inboxMessages.merge(sms.sender to sms.body, 1, Int::plus)
                            }
                            rebuiltMessages = database.withTransaction {
                                transactionRepository.deleteRebuildableSmsTransactions(
                                    java.time.LocalDateTime.ofInstant(
                                        java.time.Instant.ofEpochMilli(scanStartTime), java.time.ZoneId.systemDefault()
                                    ),
                                    inboxMessages
                                )
                            }
                            accountBalanceRepository.deleteRebuildableBalances()
                        } finally {
                            Trace.endSection()
                        }
                        Log.i(TAG, "Force resync: SMS rows the inbox still holds cleared (loans, groups, deleted, non-SMS and missing-SMS rows kept)")
                    }

                    val now = System.currentTimeMillis()

                    Trace.beginSection("preloadCaches")
                    val scanContext = try {
                        ScanRunContext(
                            merchantCategories = merchantMappingRepository.getAllMappingsAsMap(),
                            merchantAliases = ruleRepository.getMerchantAliases(),
                            categoryIsIncome = database.categoryDao().getAllCategoriesList().associate { it.name to it.isIncome },
                            rulesByType = TransactionType.entries.associateWith { type ->
                                ruleRepository.getActiveRulesByType(type)
                            },
                            accountsBeforeRebuild = accountsBeforeRebuild,
                            rebuildStartedAt = rebuildStartedAt,
                            trackedAccounts = trackedAccounts,
                            listedAccounts = listedAccounts,
                            rebuiltMessages = rebuiltMessages,
                            atmCashWallets = if (userPreferencesRepository.atmCashToWallet.first()) {
                                accountBalanceRepository.getAllLatestBalancesOnce().cashWallets()
                            } else emptyList(),
                            lastTry = recorder.givesUpOnFailedSaves,
                        )
                    } finally {
                        Trace.endSection()
                    }
                    Log.i(TAG, "Caches: ${scanContext.merchantCategories.size} merchant mappings, ${scanContext.rulesByType.values.map { it.size }.sum()} rules")

                    // Fast COUNT queries — avoids loading all messages before the pipeline
                    val source = DeviceSmsMessageSource(applicationContext)
                    val total = source.count(scanStartTime)
                    val parserConcurrency = maxOf(1, Runtime.getRuntime().availableProcessors() - 1)
                    Log.i(TAG, "Pipeline: $parserConcurrency parsers | 1 saver | $total messages")

                    val stats = ProcessingStats(total = total).also { recorder.stats = it }
                    reportProgress(stats)

                    val writer = ScanTransactionWriter(
                        transactionRepository = transactionRepository,
                        subscriptionRepository = subscriptionRepository,
                        accountBalanceRepository = accountBalanceRepository,
                        cardRepository = cardRepository,
                        ruleRepository = ruleRepository,
                        ruleEngine = ruleEngine,
                        tagRepository = tagRepository,
                        unrecognizedSmsRepository = unrecognizedSmsRepository,
                        ignoredAccountsStore = ignoredAccountsStore,
                        database = database,
                        bankAccountMerges = bankAccountMerges,
                        scanContext = scanContext,
                        rowsToSettle = rowsToSettle,
                    )
                    val classifier = SmsScanClassifier(
                        recentSinceMillis = recentSinceMillis,
                        taughtTemplates = taughtTemplates,
                        subscriptionRepository = subscriptionRepository,
                        saveBalanceNotification = writer::saveBalanceNotification,
                        keepCardReceipt = { cardBillMatcher.keep(it.sender, it.body, java.time.Instant.ofEpochMilli(it.timestamp).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime()) },
                    )
                    val pipeline = SmsScanPipeline(
                        source = source,
                        classify = classifier::classify,
                        isTaught = classifier::matchesTaughtTemplate,
                        writer = writer,
                        parserConcurrency = parserConcurrency,
                        onProgress = { reportProgress(it) },
                        onTransactionsChanged = {
                            com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(applicationContext)
                        },
                    )

                    val totalTime = measureTimeMillis {
                        pipeline.run(scanStartTime, stats)
                        // Saves that kept failing over several scans don't hold the cursor any more.
                        if (stats.mayAdvanceCursor() || recorder.givesUpOnFailedSaves) {
                            cursorToPersist = now
                        } else {
                            Log.w(TAG, "${stats.failed.get()} saves failed: scan cursor kept so the next scan reads them again")
                        }
                        reportProgress(stats)
                    }
                    stats to totalTime
                }

                Log.i(TAG, buildSummary(stats, totalTime))
                SmsScanCleanup(
                    unrecognizedSmsRepository = unrecognizedSmsRepository,
                    transactionRepository = transactionRepository,
                    accountBalanceRepository = accountBalanceRepository,
                    ruleRepository = ruleRepository,
                    llmRepository = llmRepository,
                    database = database,
                ).run(savedAny = stats.saved.get() > 0)
                // After the rebuilt accounts got their types back (a loan's leg is signed by
                // its type) and after cleanup, which may drop a row the scan saved. Before the
                // cursor moves: a scan stopped in between reads these messages again, and a
                // row it finds booked is queued again. A row that failed to settle counts as
                // a failed message: the cursor stays and a whole-window scan stays owed, as for
                // a failed save, so the next scan reads it again however old it is.
                val unsettled = smsTransferLinker.settleAll(rowsToSettle, rebuildStartedAt)
                if (unsettled > 0) {
                    stats.failed.addAndGet(unsettled)
                    Log.w(TAG, "$unsettled transfer links failed: the next scan settles them again")
                }
                // Every kept receipt: a debit or the card's purchases may only just have been read.
                try {
                    if (cardBillMatcher.match() > 0) {
                        com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(applicationContext)
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Log.e(TAG, "Card bill matching failed: ${e.message}", e)
                }
                cursorToPersist?.let { now ->
                    if (unsettled == 0 || recorder.givesUpOnFailedSaves) persistScanState(now, needsFullScan)
                }
                // Materialise any due income-autopay phantoms (#371). Runs after
                // SMS processing so a real INCOME SMS that landed for the same
                // amount + merchant in this scan can dedupe via the autopay hash
                // check if the user manually re-uses the same hash format later.
                try {
                    generateIncomeAutopayUseCase.execute()
                } catch (e: Exception) {
                    Log.e(TAG, "Income autopay phantom creator failed: ${e.message}", e)
                }
                reportProgress(stats)
                // WorkManager clears `progress` once work finishes, so a caller
                // reading the result on SUCCEEDED saw every count as 0 — onboarding
                // said "No transactions found" after importing a whole inbox. Hand
                // the final counts back as output data.
                Result.success(
                    completionData(stats.total, stats.processed.get(), stats.parsed.get(), stats.saved.get())
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "SMS worker ended early (stopped=$isStopped)", e)
            Result.failure()
        } finally {
            Trace.endSection()
            // The scan's outcome is recorded either way: show it on the check-up widget.
            com.pennywiseai.tracker.widget.WidgetRefresher.refreshTrackingCheckup(applicationContext)
        }
    }

    // ─── Progress ─────────────────────────────────────────────────────────────

    private suspend fun reportProgress(stats: ProcessingStats) {
        try {
            setProgress(progressData(stats))
        } catch (_: Exception) {}
    }

    private suspend fun persistScanState(now: Long, needsFullScan: Boolean) {
        // Persist scan state after all stages (including saving) finish successfully
        userPreferencesRepository.setLastScanTimestamp(now)
        if (needsFullScan) {
            val scanMonths = userPreferencesRepository.getSmsScanMonths()
            val scanAllTime = userPreferencesRepository.getSmsScanAllTime()
            val scanUseCustomDate = userPreferencesRepository.getSmsScanUseCustomDate()
            userPreferencesRepository.setLastScanPeriod(
                SmsScanParamsCalculator.resolveLastScanPeriod(
                    scanAllTime = scanAllTime,
                    scanUseCustomDate = scanUseCustomDate,
                    scanMonths = scanMonths,
                )
            )
        }
    }

    // ─── Scan window ───────────────────────────────────────────────────────────

    /** Computes scan params without reading any message bodies. */
    private suspend fun computeScanParams(forceResync: Boolean): Pair<Long, Boolean> {
        val params = SmsScanParamsCalculator.compute(
            SmsScanParamsInput(
                forceResync = forceResync,
                lastScanTimestamp = userPreferencesRepository.getLastScanTimestamp().first(),
                scanMonths = userPreferencesRepository.getSmsScanMonths(),
                scanAllTime = userPreferencesRepository.getSmsScanAllTime(),
                scanUseCustomDate = userPreferencesRepository.getSmsScanUseCustomDate(),
                scanCustomDateMillis = userPreferencesRepository.getSmsScanCustomDate(),
                lastScanPeriod = userPreferencesRepository.getLastScanPeriod().first(),
                nowMillis = System.currentTimeMillis(),
            )
        )
        return params.scanStartTime to params.needsFullScan
    }

    // ─── Logging ──────────────────────────────────────────────────────────────

    private fun buildSummary(stats: ProcessingStats, elapsedMs: Long) = """
        ┌─────── SMS Worker Complete ──────────────────
        │  Total     : ${stats.total}
        │  Processed : ${stats.processed.get()}
        │  Parsed    : ${stats.parsed.get()}
        │  Saved     : ${stats.saved.get()}
        │  Duplicates: ${stats.duplicates.get()}
        │  Elapsed   : ${elapsedMs}ms
        │  Speed     : ${"%.1f".format(if (elapsedMs > 0) stats.processed.get() * 1000f / elapsedMs else 0f)} msg/s
        └──────────────────────────────────────────────
    """.trimIndent()
}
