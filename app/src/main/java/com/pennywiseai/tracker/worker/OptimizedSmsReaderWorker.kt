package com.pennywiseai.tracker.worker

import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.parser.core.bank.BankParserFactory
import com.pennywiseai.tracker.data.preferences.BankAccountMergeStore
import kotlinx.coroutines.sync.withLock

import com.pennywiseai.tracker.receiver.BankNotificationConfig
import com.pennywiseai.tracker.R
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import android.os.Trace
import android.provider.Telephony
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.hilt.work.HiltWorker
import androidx.work.*
import com.pennywiseai.parser.core.MessageTemplate
import com.pennywiseai.parser.core.MessageTemplates
import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.bank.*
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.CardType
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.UnrecognizedSmsEntity
import com.pennywiseai.tracker.data.manager.EmailChannelTag
import com.pennywiseai.tracker.data.manager.TransactionConflictMerger
import com.pennywiseai.tracker.data.manager.TransactionDeduplication
import com.pennywiseai.tracker.email.conflict.EmailConflictNotifier
import com.pennywiseai.tracker.email.conflict.EmailConflictStore
import com.pennywiseai.tracker.data.mapper.atEnqueuedAccount
import com.pennywiseai.tracker.data.mapper.DeferredBalanceInput
import com.pennywiseai.tracker.data.mapper.toEntity
import com.pennywiseai.tracker.data.mapper.toEntityType
import com.pennywiseai.tracker.utils.BalanceCalculator
import com.pennywiseai.tracker.core.TimeConstants
import com.pennywiseai.tracker.data.manager.SmsScanParamsCalculator
import com.pennywiseai.tracker.data.manager.SmsScanParamsInput
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.preferences.LearnedSendersStore
import com.pennywiseai.tracker.data.preferences.TaughtTemplatesStore
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.*
import com.pennywiseai.tracker.domain.model.rule.LocationRuleChange
import com.pennywiseai.tracker.domain.model.rule.TransactionRule
import com.pennywiseai.tracker.domain.model.rule.locationChange
import com.pennywiseai.tracker.domain.model.rule.tagChanges
import com.pennywiseai.tracker.domain.repository.RuleRepository
import com.pennywiseai.tracker.domain.service.RuleEngine
import com.pennywiseai.tracker.domain.smsimport.SmsScanCounts
import com.pennywiseai.tracker.presentation.common.isCategoryNameCompatibleWithType
import com.pennywiseai.tracker.utils.CurrencyFormatter
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.first
import kotlinx.datetime.toJavaLocalDateTime
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Currency
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.system.measureTimeMillis

/**
 * Optimized SMS Worker — parallel parse → sequential save pipeline.
 *
 * Architecture:
 * ┌────────────────────────────────────────────────────────────────────┐
 * │  readSmsMessages()  ──►  [feed]                                   │
 * │                               │                                   │
 * │              ┌────────────────┘  (N coroutines, Dispatchers.Default)│
 * │              ▼                                                    │
 * │        [parse in parallel]  ──►  [results]                        │
 * │                                        │                          │
 * │              ┌─────────────────────────┘  (1 coroutine, Dispatchers.IO)│
 * │              ▼                                                    │
 * │        [sequential DB save + balance update]                      │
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
    private val userPreferencesRepository: UserPreferencesRepository,
    private val unrecognizedSmsRepository: UnrecognizedSmsRepository,
    private val ruleRepository: RuleRepository,
    private val database: com.pennywiseai.tracker.data.database.PennyWiseDatabase,
    private val ignoredAccountsStore: IgnoredAccountsStore,
    private val ruleEngine: RuleEngine,
    private val tagRepository: TagRepository,
    private val transactionLocationRepository: TransactionLocationRepository,
    private val generateIncomeAutopayUseCase: com.pennywiseai.tracker.domain.usecase.GenerateIncomeAutopayUseCase,
    private val categoryRepository: com.pennywiseai.tracker.data.repository.CategoryRepository,
    private val emailConflictStore: EmailConflictStore,
    private val emailConflictNotifier: EmailConflictNotifier,
    private val freezePeriodDao: com.pennywiseai.tracker.data.database.dao.FreezePeriodDao,
    taughtTemplatesStore: TaughtTemplatesStore
) : CoroutineWorker(appContext, workerParams) {
    private val bankAccountMerges = BankAccountMergeStore(appContext)
    private val taughtTemplates by lazy {
        taughtTemplatesStore.all().groupBy { it.senderKey }
    }

    companion object {
        const val TAG                               = "OptimizedSmsReaderWorker"
        const val WORK_NAME                         = "optimized_sms_reader_work"
        const val INPUT_FORCE_RESYNC                = "input_force_resync"
        // Re-read the whole scan window without deleting anything: adds what an
        // earlier scan missed and keeps every edit (the gentle "scan again").
        const val INPUT_RESCAN_ALL                  = "input_rescan_all"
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

        private const val NOTIFICATION_ID           = 9001
        private const val PARSE_CHANNEL_CAPACITY    = 512
        private const val RESULT_CHANNEL_CAPACITY   = 512
        private const val UNRECOGNIZED_BATCH_SIZE   = 50
        private const val ETA_WINDOW_MS             = 2000L

        // GPay P2P is parsed by SBIBankParser and attributed to this partner bank; it is
        // the one dedup collapses and the only one that leaves a phantom account (#456).
        // Matches SBIBankParser.getBankName() and the literal in TransactionDeduplication.
        private const val GPAY_PARTNER_BANK         = "State Bank of India"

        private val ISO_CURRENCY_CODES: Set<String> by lazy {
            Currency.getAvailableCurrencies().mapTo(HashSet()) { it.currencyCode }
        }
        private val AMOUNT_NEAR_SYMBOL = Regex("""[€$£₹]\s?\.?\d|\d[\d.,]*\s?[€$£₹]""")
        private val AMOUNT_NEAR_CODE = Regex("""\b([A-Z]{3})\s?\.?\d|\d[\d.,]*\s?([A-Z]{3})\b""")

        /**
         * Whether an SMS no parser claims belongs in Unrecognized SMS (the user's way to report a bank).
         * Indian DLT senders (-T/-S) always do. Senders outside India have no DLT suffix, so for those
         * keep alphanumeric senders whose body shows an amount in a currency ("12,50 EUR", "€12.50", "EUR .93");
         * phone-number senders (people) and amount-less SMS (OTPs, promos) stay out.
         */
        internal fun isUnrecognizedCandidate(sender: String, body: String): Boolean {
            val upper = sender.uppercase()
            if (upper.endsWith("-T") || upper.endsWith("-S")) return true
            if (upper.none { it.isLetter() }) return false
            return AMOUNT_NEAR_SYMBOL.containsMatchIn(body) ||
                AMOUNT_NEAR_CODE.findAll(body).any { m ->
                    m.groupValues[1].ifEmpty { m.groupValues[2] } in ISO_CURRENCY_CODES
                }
        }

        internal fun taughtSenderKeeps(
            templates: List<MessageTemplate>,
            sender: String,
            body: String,
            timestamp: Long,
            recentSince: Long
        ): Boolean = MessageTemplates.matchAny(templates, body, sender, timestamp) != null ||
            (timestamp > recentSince && MessageTemplates.looksLikeMoney(sender, body))

        private val SMS_PROJECTION = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.DATE,
            Telephony.Sms.BODY,
            Telephony.Sms.TYPE
        )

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

    // ─── Run-scoped values (computed once in doWork, reused across all coroutines) ──

    /** Cached at class level — eliminates a system call on every SMS timestamp conversion. */
    private val systemZone: ZoneId = ZoneId.systemDefault()

    /** Set once at the start of doWork to avoid calling LocalDateTime.now() per SMS. */
    private var thirtyDaysAgoMillis: Long = 0L

    /** O(1) sender-to-parser lookup. Factory is only called once per unique sender string. */
    private class ParserHolder(val parsers: List<BankParser>)
    private val parserCache = java.util.concurrent.ConcurrentHashMap<String, ParserHolder>(256)
    private fun cachedParsers(sender: String): List<BankParser> =
        parserCache.computeIfAbsent(sender) { ParserHolder(BankParserFactory.getParsers(sender)) }.parsers

    /**
     * Merchant-name to custom category, preloaded once at scan start.
     * Previously: 1 DB read per transaction. Now: 1 DB read total, O(1) lookup per transaction.
     */
    private var merchantMappingCache: Map<String, String> = emptyMap()

    /** Category name to its income flag, for [mappingFits]; preloaded with the mappings. */
    private var categoryIsIncome: Map<String, Boolean> = emptyMap()

    /** Full category entities keyed by name for rule type-category compatibility checks. */
    private var categoryMap: Map<String, CategoryEntity> = emptyMap()

    /**
     * Rules preloaded by transaction type at scan start.
     * Previously: getActiveRulesByType DB call per transaction.
     * Now: one call per TransactionType (4 total), zero DB calls per transaction.
     */
    private var ruleCache: Map<TransactionType, List<TransactionRule>> = emptyMap()
    private var activeFreezePeriods: List<com.pennywiseai.tracker.data.database.entity.FreezePeriodEntity> = emptyList()

    private fun isTimeFrozen(timestamp: LocalDateTime): Boolean =
        activeFreezePeriods.any { !timestamp.isBefore(it.startDateTime) && !timestamp.isAfter(it.endDateTime) }

    private fun isTxFrozen(tx: com.pennywiseai.tracker.data.database.entity.TransactionEntity): Boolean =
        tx.isFrozen || isTimeFrozen(tx.dateTime)

    /**
     * Typed accounts as they were before a force resync wiped their rebuildable
     * balance rows, keyed by (bank, last4). A user-chosen type (#792) lives only on
     * those rows, so the rebuild reads it from here and re-tags the account after.
     * Empty unless this run is a force resync.
     */
    private var accountsBeforeRebuild: Map<Pair<String, String>, AccountBalanceEntity> = emptyMap()
    private var latestBeforeRebuild: List<AccountBalanceEntity> = emptyList()

    /**
     * When this run's force resync wiped the SMS balance rows, or null. Delta rows
     * created before it survived the wipe already holding the SMS effects being put
     * back; rows created after it (an expense added mid-rebuild) don't (#982).
     */
    private var rebuildStartedAt: LocalDateTime? = null

    // ─── Extension: DRYs up repeated timestamp conversions ───────────────────

    private fun Long.toLocalDateTime(): LocalDateTime =
        LocalDateTime.ofInstant(Instant.ofEpochMilli(this), systemZone)

    // ─── Data classes ─────────────────────────────────────────────────────────

    private data class SmsMessage(
        val id: Long,
        val sender: String,
        val timestamp: Long,
        val body: String,
        val type: Int,
        val isRcs: Boolean = false
    )

    /**
     * Sealed result from the parse stage — each outcome is a distinct type,
     * impossible states are unrepresentable.
     */
    private sealed class ParseResult {
        abstract val sms: SmsMessage

        /** Promo/gov/unknown sender — discard silently. */
        data class Discard(override val sms: SmsMessage) : ParseResult()

        /** Unknown -T/-S sender — save to unrecognized table for review. */
        data class StoreUnrecognized(override val sms: SmsMessage) : ParseResult()

        /**
         * Subscription mandate or balance update.
         * [onSave] captures the exact typed repository call at parse time;
         * invoked in the sequential save coroutine.
         */
        class SpecialNotification(
            override val sms: SmsMessage,
            val onSave: suspend () -> Unit
        ) : ParseResult()

        /** Normal debit/credit — ready to be written to the transactions table. */
        data class Transaction(
            override val sms: SmsMessage,
            val parsed: ParsedTransaction
        ) : ParseResult()
    }

    /**
     * Thread-safe processing stats with a self-correcting sliding-window rate estimator.
     *
     * Root cause of wrong ETA: a 200-slot ring at 500 msg/s wraps in 0.4 s, so
     * msgPerSec() was measuring only ~0.4 s instead of the intended 2 s window —
     * producing a 5× inflated rate and a 5× underestimated ETA.
     *
     * Fix:
     *  1. Ring size 8192 (power-of-2 for cheap bitmask modulo) — handles up to
     *     ~2730 msg/s within ETA_WINDOW_MS = 3 s without wrapping.
     *  2. Bounds check: only count timestamps that are BOTH > cutoff AND <= now,
     *     so stale zeros from the uninitialized ring never inflate the count.
     *  3. Warmup fallback: if the window has fewer than MIN_SAMPLES entries, fall
     *     back to the overall elapsed average — ETA is always a real number from t=0.
     *  4. ETA clamped to 0 — can't go negative when processed > total in a race.
     *
     * Self-correction: msgPerSec() recomputes from the live ring on every call, so a
     * sudden slowdown (e.g. save coroutine hits a slow DB write) is reflected within
     * one ETA_WINDOW_MS interval automatically.
     */
    private class ProcessingStats(val total: Int) {
        val processed = AtomicInteger(0)
        val parsed    = AtomicInteger(0)
        val saved     = AtomicInteger(0)
        val duplicates = AtomicInteger(0)
        val blocked   = AtomicInteger(0)
        val excluded  = AtomicInteger(0)
        val unrecognised = AtomicInteger(0)
        val special   = AtomicInteger(0)
        val discarded = AtomicInteger(0)
        val failed    = AtomicInteger(0)
        val notRead   = AtomicInteger(0)
        val startTime = System.currentTimeMillis()

        private val RING_SIZE          = 8192
        private val MIN_SAMPLES        = 10
        private val ring               = java.util.concurrent.atomic.AtomicLongArray(RING_SIZE)
        private val head               = AtomicInteger(0)
        private val writtenCount       = AtomicInteger(0)

        fun recordCompletion() {
            val pos = head.getAndIncrement() and (RING_SIZE - 1)
            ring.lazySet(pos, System.currentTimeMillis())
            if (writtenCount.get() < RING_SIZE) writtenCount.incrementAndGet()
        }

        fun elapsedMs() = System.currentTimeMillis() - startTime

        fun msgPerSec(): Float {
            val now      = System.currentTimeMillis()
            val cutoff   = now - ETA_WINDOW_MS
            var count    = 0
            val mask     = RING_SIZE - 1
            val limit    = writtenCount.get()
            val currentHead = head.get()
            for (i in 0 until limit) {
                val pos = (currentHead - 1 - i) and mask
                val ts  = ring.get(pos)
                if (ts in (cutoff + 1)..now) count++
            }
            return when {
                count >= MIN_SAMPLES ->
                    count / (ETA_WINDOW_MS / 1000f)

                else -> {
                    val elapsedSec = elapsedMs() / 1000f
                    val done       = processed.get()
                    if (elapsedSec > 0.1f && done > 0) done / elapsedSec else 0f
                }
            }
        }

        fun etaSec(): Int {
            val mps       = msgPerSec()
            val remaining = total - processed.get()
            return if (mps > 0f && remaining > 0) maxOf(0, (remaining / mps).toInt()) else 0
        }

        fun counts() = SmsScanCounts(
            saved = saved.get(),
            duplicates = duplicates.get(),
            excluded = excluded.get(),
            unrecognised = unrecognised.get(),
            special = special.get(),
            discarded = discarded.get(),
            failed = failed.get(),
            notRead = notRead.get(),
        )

        fun mayAdvanceCursor(): Boolean = failed.get() == 0 && notRead.get() == 0
    }

    private enum class SaveOutcome {
        SAVED,
        UPDATED_DUPLICATE,
        SKIPPED_DUPLICATE,
        EXCLUDED,
        FAILED
    }

    private data class DeferredBalanceUpdate(
        // Capture the rule-selected account, then check it again at consumption.
        val input: DeferredBalanceInput,
        val transactionId: Long
    )

    // ─── Expedited work ───────────────────────────────────────────────────────

    override suspend fun getForegroundInfo(): ForegroundInfo =
        ForegroundInfo(NOTIFICATION_ID, buildProgressNotification(applicationContext, 0, 0))

    // ─── Entry point ──────────────────────────────────────────────────────────

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!userPreferencesRepository.getHasCompletedSmsScanAuth()) {
            Log.w(TAG, "Cannot run SMS scan: initial SMS biometric authentication not completed")
            return@withContext Result.failure()
        }

        Process.setThreadPriority(Process.THREAD_PRIORITY_FOREGROUND)
        thirtyDaysAgoMillis = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000
        val recorder = ScanOutcomeRecorder(userPreferencesRepository)
        runCatching {
            setForeground(
                ScanNotificationHelper.createForegroundInfo(
                    context = applicationContext,
                    workId = id,
                    notificationId = ScanNotificationHelper.SMS_NOTIFICATION_ID,
                    title = applicationContext.getString(R.string.sms_scan_title),
                    processed = 0,
                    total = 0,
                    estimatedRemainingMs = 0L
                )
            )
        }

        Trace.beginSection("SmsWorker.doWork")
        try {
            recorder.run(isStopped = { isStopped }) {
                val hasPermission = ContextCompat.checkSelfPermission(
                    applicationContext,
                    Manifest.permission.READ_SMS
                ) == PackageManager.PERMISSION_GRANTED
                if (!hasPermission) {
                    Log.w(TAG, "Cannot run SMS scan: READ_SMS permission not granted")
                    throw SecurityException("READ_SMS permission not granted")
                }

                val forceResync = inputData.getBoolean(INPUT_FORCE_RESYNC, false)
                val rescanAll = inputData.getBoolean(INPUT_RESCAN_ALL, false)
                val isDbEmpty = transactionRepository.countAllTransactions() == 0
                val retryWindow = recorder.fullWindow
                Log.i(
                    TAG,
                    "Starting SMS worker (forceResync=$forceResync, rescanAll=$rescanAll, isDbEmpty=$isDbEmpty, retryWindow=$retryWindow)"
                )

                // The window is computed before any delete: a rebuild may only drop
                // rows it will re-read.
                val (scanStartTime, needsFullScan) = computeScanParams(forceResync || rescanAll || isDbEmpty || retryWindow)
                if (needsFullScan) recorder.markFullWindow()

            if (forceResync) {
                rebuildStartedAt = LocalDateTime.now()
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
                    val snapshot = accountBalanceRepository.getAllLatestBalancesOnce()
                    latestBeforeRebuild = snapshot
                    accountsBeforeRebuild = snapshot
                        .filter { it.accountType != null }
                        .associateBy { it.bankName to it.accountLast4 }
                    transactionRepository.deleteRebuildableSmsTransactions(
                        java.time.LocalDateTime.ofInstant(
                            java.time.Instant.ofEpochMilli(scanStartTime), java.time.ZoneId.systemDefault()
                        )
                    )
                    accountBalanceRepository.deleteRebuildableBalances()
                } finally {
                    Trace.endSection()
                }
                Log.i(TAG, "Force resync: SMS rows cleared (loans, groups, deleted and non-SMS rows kept)")
            }

            val now = System.currentTimeMillis()

            Trace.beginSection("preloadCaches")
            try {
                merchantMappingCache = merchantMappingRepository.getAllMappingsAsMap()
                val allCategories = database.categoryDao().getAllCategoriesList()
                categoryIsIncome = allCategories.associate { it.name to it.isIncome }
                categoryMap = allCategories.associateBy { it.name }
                ruleCache = TransactionType.entries.associateWith { type ->
                    ruleRepository.getActiveRulesByType(type)
                }
                activeFreezePeriods = freezePeriodDao.getEnabledSync()
            } finally {
                Trace.endSection()
            }
            Log.i(TAG, "Caches: ${merchantMappingCache.size} merchant mappings, ${ruleCache.values.map { it.size }.sum()} rules")

            // Fast COUNT queries — avoids loading all messages before the pipeline
            val smsCount = countSmsMessages(scanStartTime)
            val rcsCount = countRcsMessages(scanStartTime / 1000)
            val total = smsCount + rcsCount
            val parserConcurrency = maxOf(1, Runtime.getRuntime().availableProcessors() - 1)
            Log.i(TAG, "Pipeline: $parserConcurrency parsers | 1 saver | $total messages")

            val stats = ProcessingStats(total = total).also { s ->
                recorder.countsProvider = s::counts
            }
            reportProgress(stats)

            val totalTime = try {
                measureTimeMillis {
                    streamPipeline(scanStartTime, stats, parserConcurrency)
                    if (stats.mayAdvanceCursor() || recorder.givesUpOnFailedSaves) {
                        persistScanState(now, needsFullScan)
                    } else {
                        Log.w(
                            TAG,
                            "${stats.failed.get()} saves / ${stats.notRead.get()} reads failed: scan cursor kept so the next scan reads them again"
                        )
                    }
                    reportProgress(stats)
                }
            } finally {
                // Rows rebuilt from balance-only SMS don't pass through processBalanceUpdate,
                // so put each typed account's type and card bill fields back even if interrupted (#792, #1328).
                withContext(NonCancellable) {
                    runCatching {
                        for (row in accountsBeforeRebuild.values) accountBalanceRepository.restoreAccountType(row)
                        for (row in latestBeforeRebuild) accountBalanceRepository.keepAccountFields(row)
                    }.onFailure { err -> Log.e(TAG, "Failed to restore rebuilt accounts", err) }
                }
            }

            Log.i(TAG, buildSummary(stats, totalTime))
            cleanUpAndFinalize(stats)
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

        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Fatal error in SMS worker", e)
            Result.failure()
        } finally {
            com.pennywiseai.tracker.widget.WidgetRefresher.refreshTrackingCheckup(applicationContext)
            Trace.endSection()
        }
    }

    private suspend fun persistScanState(now: Long, needsFullScan: Boolean) {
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

    // ─── Pipeline ─────────────────────────────────────────────────────────────

    private suspend fun streamPipeline(
        scanStartTime: Long,
        stats: ProcessingStats,
        parserConcurrency: Int
    ) = coroutineScope {
        val feed    = Channel<SmsMessage>(PARSE_CHANNEL_CAPACITY)
        val results = Channel<ParseResult>(RESULT_CHANNEL_CAPACITY)
        val feedError = AtomicReference<Exception?>(null)

        // Stage 1 – Feed (streams SMS cursor + RCS directly into the channel)
        launch(Dispatchers.IO) {
            try {
                streamSmsToChannel(feed, scanStartTime, feedError)
                streamRcsToChannel(feed, scanStartTime / 1000, stats, feedError)
            } finally {
                feed.close()
            }
        }

        // Stage 2 – Parse (all available CPU cores)
        val parserJobs = (1..parserConcurrency).map { id ->
            launch(Dispatchers.Default) {
                Process.setThreadPriority(Process.THREAD_PRIORITY_FOREGROUND)
                Trace.beginSection("parse.$id")
                try {
                    for (sms in feed) {
                        try {
                            results.send(parseSms(sms))
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            Log.e(TAG, "Error parsing SMS from ${sms.sender}: ${e.message}")
                            results.send(ParseResult.Discard(sms))
                        }
                    }
                } finally {
                    Trace.endSection()
                }
            }
        }

        // Close results once all parsers finish
        launch(Dispatchers.Default) {
            parserJobs.joinAll()   // joinAll() preferred over forEach { it.join() }
            results.close()
        }

        // Stage 3 – Save (single sequential coroutine — no balance race conditions)
        // Balance updates run concurrently via a dedicated consumer so they never block the saver.
        val balanceUpdates = Channel<DeferredBalanceUpdate>(Channel.BUFFERED)
        val balanceUpdater = launch(Dispatchers.IO) {
            for (update in balanceUpdates) {
                try { BankAccountMergeStore.mutationMutex.withLock {
                    processBalanceUpdate(update.input, update.transactionId)
                } }
                catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.e(TAG, "Balance update failed: ${e.message}")
                }
            }
        }

        val saver = launch(Dispatchers.IO) {
            Process.setThreadPriority(Process.THREAD_PRIORITY_FOREGROUND)
            val unrecognizedBatch = ArrayList<SmsMessage>(UNRECOGNIZED_BATCH_SIZE)
            val seenInboxTimestamps = HashMap<Pair<String, String>, MutableList<Long>>()
            var widgetNeedsUpdate = false
            var lastReportTime = 0L

            Trace.beginSection("save")
            try {
                for (result in results) {
                    val p = stats.processed.incrementAndGet()
                    stats.recordCompletion()

                    when (result) {
                        is ParseResult.Discard            -> stats.discarded.incrementAndGet()
                        is ParseResult.StoreUnrecognized  -> {
                            stats.unrecognised.incrementAndGet()
                            unrecognizedBatch.add(result.sms)
                            if (unrecognizedBatch.size >= UNRECOGNIZED_BATCH_SIZE)
                                flushUnrecognizedAndCount(unrecognizedBatch, stats)
                        }
                        is ParseResult.SpecialNotification -> {
                            try {
                                result.onSave()
                                stats.special.incrementAndGet()
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                Log.e(TAG, "Error saving special notification: ${e.message}")
                                stats.failed.incrementAndGet()
                            }
                        }
                        is ParseResult.Transaction -> {
                            stats.parsed.incrementAndGet()
                            Trace.beginSection("saveTransaction")
                            try {
                                when (saveTransaction(result.parsed, result.sms, stats, balanceUpdates, seenInboxTimestamps)) {
                                    SaveOutcome.SAVED -> {
                                        stats.saved.incrementAndGet()
                                        widgetNeedsUpdate = true
                                    }
                                    SaveOutcome.UPDATED_DUPLICATE -> {
                                        stats.duplicates.incrementAndGet()
                                        widgetNeedsUpdate = true
                                    }
                                    SaveOutcome.SKIPPED_DUPLICATE -> {
                                        stats.duplicates.incrementAndGet()
                                    }
                                    SaveOutcome.EXCLUDED -> stats.excluded.incrementAndGet()
                                    SaveOutcome.FAILED -> stats.failed.incrementAndGet()
                                }
                            } finally {
                                Trace.endSection()
                            }
                        }
                    }

                    val nowMs = System.currentTimeMillis()
                    if (nowMs - lastReportTime >= 250L || p == 1 || p == stats.total) {
                        reportProgress(stats)
                        lastReportTime = nowMs
                    }
                }
            } finally {
                Trace.endSection()
            }

            if (unrecognizedBatch.isNotEmpty()) flushUnrecognizedAndCount(unrecognizedBatch, stats)
            if (widgetNeedsUpdate) {
                com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(applicationContext)
            }
        }

        saver.join()
        balanceUpdates.close()
        balanceUpdater.join()
        feedError.get()?.let { throw it }

        reportProgress(stats)
    }

    // ─── Stage 2: Parse (plain fun — no suspend overhead on the hot path) ─────

    private fun parseSms(sms: SmsMessage): ParseResult {
        val upper = sms.sender.uppercase()

        if (upper.endsWith("-P") || upper.endsWith("-G"))
            return ParseResult.Discard(sms)

        val parsers = cachedParsers(sms.sender)
        val parser = parsers.firstOrNull()
            ?: return if (isUnrecognizedCandidate(sms.sender, sms.body) || keptForTaughtSender(sms))
                ParseResult.StoreUnrecognized(sms)
            else
                ParseResult.Discard(sms)

        val isRecent = sms.timestamp > thirtyDaysAgoMillis

        // Subscription/balance special-cases are bank-type specific; the primary
        // parser is enough (shared-sender M-Pesa parsers aren't special-cased).
        checkSubscriptionOrBalance(parser, sms, isRecent)?.let { return it }

        // Shared senders (M-Pesa KE/TZ/MZ): first candidate whose content parses.
        val parsed = parsers.firstNotNullOfOrNull { it.parse(sms.body, sms.sender, sms.timestamp) }
            ?: return if (keptForTaughtSender(sms)) ParseResult.StoreUnrecognized(sms) else ParseResult.Discard(sms)

        return ParseResult.Transaction(sms, parsed)
    }

    private fun keptForTaughtSender(sms: SmsMessage): Boolean {
        val templates = taughtTemplates[LearnedSendersStore.normalize(sms.sender)] ?: return false
        return taughtSenderKeeps(templates, sms.sender, sms.body, sms.timestamp, thirtyDaysAgoMillis)
    }

    private fun matchesTaughtTemplate(sms: SmsMessage): Boolean {
        val templates = taughtTemplates[LearnedSendersStore.normalize(sms.sender)] ?: return false
        return MessageTemplates.matchAny(templates, sms.body, sms.sender, sms.timestamp) != null
    }

    // ─── Subscription / balance detection (pure parse, zero DB access) ────────

    /**
     * Returns a SpecialNotification whose [onSave] lambda will be invoked in the sequential
     * save coroutine. Everything is captured by value at parse time so types are preserved.
     * Returns null → normal transaction parse should proceed.
     */
    private fun checkSubscriptionOrBalance(
        parser: BankParser,
        sms: SmsMessage,
        isRecent: Boolean
    ): ParseResult? = when (parser) {

        is SBIBankParser -> {
            if (!parser.isUPIMandateNotification(sms.body) || !isRecent) null
            else parser.parseUPIMandateSubscription(sms.body)?.let { info ->
                ParseResult.SpecialNotification(sms) {
                    subscriptionRepository.createOrUpdateFromSBIMandate(info, parser.getBankName(), sms.body)
                }
            }
        }

        is PNBBankParser -> {
            if (!parser.isUPIMandateNotification(sms.body) || !isRecent) null
            else parser.parseUPIMandateSubscription(sms.body)?.let { info ->
                ParseResult.SpecialNotification(sms) {
                    subscriptionRepository.createOrUpdateFromMandate(info, parser.getBankName(), sms.body)
                }
            }
        }

        is FederalBankParser -> when {
            parser.isMandateCreationNotification(sms.body) ->
                parser.parseEMandateSubscription(sms.body)?.let { info ->
                    ParseResult.SpecialNotification(sms) {
                        subscriptionRepository.createOrUpdateFromFederalBankMandate(info, parser.getBankName(), sms.body)
                    }
                }
            else ->
                parser.parseFutureDebit(sms.body)?.let { info ->
                    // Process if the SMS is recent, OR if the payment date is still in the future
                    // (a mandate from 45 days ago with next-debit next week must still create the subscription).
                    val paymentStillUpcoming = info.nextDeductionDate?.let { dateStr ->
                        try {
                            java.time.LocalDate.parse(
                                dateStr,
                                java.time.format.DateTimeFormatter.ofPattern(info.dateFormat)
                            ).isAfter(java.time.LocalDate.now())
                        } catch (_: Exception) { false }
                    } ?: false

                    if (isRecent || paymentStillUpcoming) {
                        ParseResult.SpecialNotification(sms) {
                            subscriptionRepository.createOrUpdateFromFederalBankMandate(info, parser.getBankName(), sms.body)
                        }
                    } else null
                }
        }

        is HDFCBankParser -> {
            val actions = mutableListOf<suspend () -> Unit>()
            if (parser.isBalanceUpdateNotification(sms.body)) {
                parser.parseBalanceUpdate(sms.body)?.let { info ->
                    actions += { saveBalanceNotification(info, parser.getCurrency(), sms) }
                }
                // If unparseable as balance update, fall through to check eMandate/futureDebit below
            }
            if (parser.isEMandateNotification(sms.body) && isRecent)
                parser.parseEMandateSubscription(sms.body)?.let { info ->
                    actions += { subscriptionRepository.createOrUpdateFromEMandate(info, parser.getBankName(), sms.body) }
                }
            if (parser.isFutureDebitNotification(sms.body) && isRecent)
                parser.parseFutureDebit(sms.body)?.let { info ->
                    actions += { subscriptionRepository.createOrUpdateFromEMandate(info, parser.getBankName(), sms.body) }
                }
            if (actions.isNotEmpty()) ParseResult.SpecialNotification(sms) {
                actions.forEach { action ->
                    try { action() } catch (e: Exception) {
                        Log.e(TAG, "HDFC action failed: ${e.message}", e)
                    }
                }
            } else null
        }

        is IndianBankParser -> {
            if (!parser.isMandateNotification(sms.body) || !isRecent) null
            else parser.parseMandateSubscription(sms.body)?.let { info ->
                ParseResult.SpecialNotification(sms) {
                    subscriptionRepository.createOrUpdateFromIndianBankMandate(info, parser.getBankName(), sms.body)
                }
            }
        }

        is IndusIndBankParser -> {
            if (!parser.isBalanceUpdateNotification(sms.body)) null
            else parser.parseBalanceUpdate(sms.body)?.let { info ->
                ParseResult.SpecialNotification(sms) {
                    saveBalanceNotification(info, parser.getCurrency(), sms)
                }
            }
        }

        else -> null
    }

    private suspend fun saveBalanceNotification(
        info: BaseIndianBankParser.BaseBalanceUpdateInfo,
        currency: String,
        sms: SmsMessage
    ) = BankAccountMergeStore.mutationMutex.withLock {
        val suffix = info.accountLast4?.let { bankAccountMerges.resolveSuffix(info.bankName, currency, it) }
        val balanceTimestamp = info.asOfDate?.toJavaLocalDateTime() ?: sms.timestamp.toLocalDateTime()
        if (isTimeFrozen(balanceTimestamp)) return@withLock
        // Balance-only notifications bypass saveTransaction, so apply the same account gates here.
        if (!ignoredAccountsStore.isIgnored(info.bankName, suffix)) {
            accountBalanceRepository.insertBalanceUpdate(
                bankName = info.bankName,
                accountLast4 = suffix ?: "XXXX",
                balance = info.balance,
                timestamp = balanceTimestamp,
                currency = currency
            )
        }
    }

    // ─── Stage 3b: Regular transactions ──────────────────────────────────────

    private suspend fun saveTransaction(
        parsedInput: ParsedTransaction,
        sms: SmsMessage,
        stats: ProcessingStats,
        balanceUpdates: SendChannel<DeferredBalanceUpdate>,
        seenInboxTimestamps: HashMap<Pair<String, String>, MutableList<Long>>
    ): SaveOutcome = try {
        var pendingBalance: DeferredBalanceUpdate? = null
        val outcome = BankAccountMergeStore.mutationMutex.withLock {
            coroutineScope {
                val resolvedParsed = bankAccountMerges.resolve(parsedInput)
                val smsIdSuffix = if (sms.isRcs) "rcs_${sms.id}" else "sms_${sms.id}"
                val parsed = resolvedParsed.copy(
                    transactionHash = "${resolvedParsed.generateTransactionId()}_$smsIdSuffix"
                )
                val entity = parsed.toEntity()
                if (isTimeFrozen(entity.dateTime)) return@coroutineScope SaveOutcome.EXCLUDED

                // Track exact physical inbox message occurrences in this scan so genuine identical-text
                // SMS remain separate while a ±1 min rescan matches 1-to-1 with Inbox count.
                val timestampsForSms = seenInboxTimestamps.getOrPut(sms.sender to sms.body) { mutableListOf() }
                timestampsForSms.add(sms.timestamp)
                val inboxCountInWindow = timestampsForSms.count { kotlin.math.abs(it - sms.timestamp) <= 60_000L }

                // Same gate as the live receiver, including the linked account
                // behind a debit card (#826), so a rescan can't re-import what the
                // user excluded.
                val linkedAccountLast4 = if (parsed.isFromCard) {
                    parsed.accountLast4?.let {
                        cardRepository.getCard(parsed.bankName, it)?.accountLast4
                    }
                } else null
                if (ignoredAccountsStore.isIgnored(
                        entity.bankName,
                        entity.accountNumber,
                        linkedAccountLast4
                    )
                ) {
                    return@coroutineScope SaveOutcome.EXCLUDED
                }

                val hashDeferred = async { transactionRepository.getTransactionByHash(entity.transactionHash) }

                val customCategory = merchantMappingCache[entity.merchantName]
                    ?.takeIf { mappingFits(categoryIsIncome[it], entity.transactionType) }
                val mapped = if (customCategory != null) entity.copy(category = customCategory) else entity

                val activeRules = ruleCache[mapped.transactionType] ?: emptyList()
                val compatibilityCheck: (String, TransactionType) -> Boolean = { categoryName, type ->
                    isCategoryNameCompatibleWithType(categoryName, categoryMap, type)
                }

                if (hashDeferred.await() != null) return@coroutineScope SaveOutcome.SKIPPED_DUPLICATE

                // Check exact 1-to-1 rescan window (±1 min) against stored rows with matching body+sender.
                // Older parser versions used legacy hashes without `_sms_<id>`, and live broadcasts use `_t<ts>`.
                val windowMatches = transactionRepository.getMatchingSmsInWindow(
                    smsBody = sms.body,
                    smsSender = entity.smsSender,
                    startDate = entity.dateTime.minusMinutes(1),
                    endDate = entity.dateTime.plusMinutes(1)
                )
                if (windowMatches.size >= inboxCountInWindow) {
                    val stored = windowMatches.getOrNull(inboxCountInWindow - 1) ?: windowMatches.firstOrNull()
                    if (stored != null && !stored.isDeleted && !isTxFrozen(stored) && TransactionDeduplication.isParseArtifact(stored, entity)) {
                        transactionRepository.correctParsedAmount(stored, entity)
                    }
                    return@coroutineScope SaveOutcome.SKIPPED_DUPLICATE
                }

                var linkedDuplicateOfId: Long? = null
                var supersededEmailWinner: com.pennywiseai.tracker.data.database.entity.TransactionEntity? = null

                // Notification <-> SMS deduplication (link as duplicate instead of discarding)
                if (entity.bankName in BankNotificationConfig.notificationBankNames) {
                    val nearby = transactionRepository.getTransactionByAmountAndDateIncludingDeleted(
                        entity.amount,
                        entity.dateTime.minusMinutes(2),
                        entity.dateTime.plusMinutes(2)
                    ).filter { it.duplicateOfId == null }
                    val notifMatch = nearby.firstOrNull { candidate ->
                        TransactionDeduplication.isBookedByOtherChannel(
                            entity, listOf(candidate), BankNotificationConfig.notificationAliases
                        )
                    }
                    if (notifMatch != null) {
                        if (notifMatch.isDeleted) return@coroutineScope SaveOutcome.EXCLUDED
                        linkedDuplicateOfId = notifMatch.duplicateOfId ?: notifMatch.id
                    }
                }

                // Bidirectional SMS <-> Email automatic smart deduplication with cluster channel safeguard
                if (linkedDuplicateOfId == null) {
                    val emailCandidates = TransactionDeduplication.selectSortedCrossChannelCandidates(
                        incoming = entity,
                        candidates = transactionRepository.getTransactionByAmountAndDateIncludingDeleted(
                            entity.amount,
                            entity.dateTime.minusHours(48),
                            entity.dateTime.plusHours(48)
                        ).filter { it.duplicateOfId == null }
                    )

                    val incomingLinked = if (!entity.bankName.isNullOrBlank() && !entity.accountNumber.isNullOrBlank()) {
                        setOfNotNull(cardRepository.getCard(entity.bankName, entity.accountNumber)?.accountLast4)
                    } else emptySet()

                    var confidentEmailMatch: com.pennywiseai.tracker.data.database.entity.TransactionEntity? = null
                    for (candidate in emailCandidates) {
                        if (!candidate.isDeleted && transactionRepository.hasClusterChannelPartner(candidate, incomingIsEmail = false)) {
                            continue
                        }
                        val existingLinked = if (!candidate.bankName.isNullOrBlank() && !candidate.accountNumber.isNullOrBlank()) {
                            setOfNotNull(cardRepository.getCard(candidate.bankName, candidate.accountNumber)?.accountLast4)
                        } else emptySet()

                        val verdict = TransactionDeduplication.evaluateSmsEmailMatch(
                            existing = candidate,
                            incoming = entity,
                            incomingIsEmail = false,
                            incomingDateOnlyPrecision = false,
                            existingLinkedAccounts = existingLinked,
                            incomingLinkedAccounts = incomingLinked
                        )
                        if (verdict is TransactionDeduplication.CrossChannelVerdict.ConfidentDuplicate) {
                            confidentEmailMatch = candidate
                            break
                        }
                    }

                    if (confidentEmailMatch != null) {
                        val existing = confidentEmailMatch
                        if (existing.isDeleted) return@coroutineScope SaveOutcome.EXCLUDED
                        if (EmailChannelTag.isEmailSender(existing.smsSender) && !isTxFrozen(existing)) {
                            // SMS always takes priority over Email automatically: SMS becomes the
                            // winner and the previously stored Email row becomes a linked duplicate.
                            supersededEmailWinner = existing
                        } else {
                            linkedDuplicateOfId = existing.duplicateOfId ?: existing.id
                        }
                    }
                }

                val isBlocked = linkedDuplicateOfId == null && ruleEngine.shouldBlockTransaction(
                    transaction = mapped,
                    smsText = sms.body,
                    rules = activeRules
                ) != null
                if (isBlocked) {
                    stats.blocked.incrementAndGet()
                    return@coroutineScope SaveOutcome.EXCLUDED
                }

                val (withRules, ruleApps) = ruleEngine.evaluateRules(
                    transaction = mapped,
                    smsText = sms.body,
                    rules = activeRules,
                    categoryCompatibilityCheck = compatibilityCheck
                )

                val matchedSub = subscriptionRepository.matchTransactionToSubscription(withRules)
                // The schedule advances only once the row commits (below) — a skipped
                // duplicate or failed insert must leave next_payment_date alone.
                val ruleSetsNeedsOrWants = ruleApps.tagChanges().first.any {
                    it.equals("NEEDS", ignoreCase = true) || it.equals("WANTS", ignoreCase = true)
                }
                val needsReviewType = withRules.transactionType in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)
                // Check 12-digit UPI duplicate across providers (e.g. GPay SMS + Bank SMS)
                if (linkedDuplicateOfId == null && supersededEmailWinner == null) {
                    val upiWinner = transactionRepository.findPotentialDuplicates(withRules)
                        .firstOrNull { !it.isDeleted && it.duplicateOfId == null }
                    if (upiWinner != null) {
                        if (EmailChannelTag.isEmailSender(upiWinner.smsSender) && !isTxFrozen(upiWinner)) {
                            supersededEmailWinner = upiWinner
                        } else {
                            linkedDuplicateOfId = upiWinner.id
                        }
                    }
                }
                val effectiveSub = if (linkedDuplicateOfId == null && supersededEmailWinner?.isRecurring != true) matchedSub else null
                val finalEntity = withRules.copy(
                    isRecurring = if (matchedSub != null && linkedDuplicateOfId == null) true else withRules.isRecurring,
                    isTagReviewed = !needsReviewType || ruleSetsNeedsOrWants || linkedDuplicateOfId != null,
                    duplicateOfId = linkedDuplicateOfId
                )

                // One transaction: a charge that commits without its schedule advance
                // would leave the bill due forever — a re-scan skips the row by hash.
                val rowId = database.withTransaction {
                    transactionRepository.insertTransaction(finalEntity).also { id ->
                        if (id != -1L && finalEntity.duplicateOfId == null) {
                            effectiveSub?.let { subscriptionRepository.recordCharge(it, finalEntity.dateTime.toLocalDate()) }
                        }
                    }
                }
                if (rowId == -1L) return@coroutineScope SaveOutcome.SKIPPED_DUPLICATE

                saveRuleApplications(rowId, ruleApps, finalEntity.category, finalEntity.transactionType)
                if (finalEntity.duplicateOfId != null) {
                    return@coroutineScope SaveOutcome.SKIPPED_DUPLICATE
                }
                if (supersededEmailWinner != null) {
                    transactionRepository.demoteWinnerToNewWinner(
                        oldWinnerId = supersededEmailWinner.id,
                        newWinnerId = rowId
                    )
                    accountBalanceRepository.removeSmsTransactionBalances(supersededEmailWinner.id, rebuildStartedAt)
                }
                pendingBalance = parsedInput.atEnqueuedAccount(parsed, finalEntity)?.let {
                    DeferredBalanceUpdate(it, rowId)
                }
                SaveOutcome.SAVED
            }
        }
        // Send outside the mutation lock so the balance consumer can drain a full channel.
        pendingBalance?.let { balanceUpdates.send(it) }
        outcome
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        Log.e(TAG, "Error saving transaction: ${e.message}")
        SaveOutcome.FAILED
    }

    private suspend fun replaceRuleApplications(
        transactionId: Long,
        ruleApps: List<com.pennywiseai.tracker.domain.model.rule.RuleApplication>,
        category: String? = null,
        transactionType: TransactionType? = null
    ) {
        ruleRepository.deleteRuleApplicationsForTransaction(transactionId.toString())
        saveRuleApplications(transactionId, ruleApps, category, transactionType)
    }

    private suspend fun saveRuleApplications(
        transactionId: Long,
        ruleApps: List<com.pennywiseai.tracker.domain.model.rule.RuleApplication>,
        category: String? = null,
        transactionType: TransactionType? = null
    ) {
        if (ruleApps.isNotEmpty()) {
            ruleRepository.saveRuleApplications(
                ruleApps.map { it.copy(transactionId = transactionId.toString()) }
            )
        }
        // ADD_TAG / REMOVE_TAG live in the tag table, not on the row (#748).
        val (ruleAdd, ruleRemove) = if (ruleApps.isNotEmpty()) ruleApps.tagChanges() else emptyList<String>() to emptyList<String>()
        val add = ruleAdd.toMutableList()
        val remove = ruleRemove.toMutableList()

        if (transactionType in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)) {
            val hasNeeds = add.any { it.equals("NEEDS", ignoreCase = true) }
            val hasWants = add.any { it.equals("WANTS", ignoreCase = true) }
            if (!hasNeeds && !hasWants && category != null) {
                val cat = categoryRepository.getCategoryByName(category)
                val defaultTag = cat?.defaultTag ?: "WANTS"
                add.add(defaultTag)
            }
        }

        if (add.isNotEmpty() || remove.isNotEmpty()) tagRepository.applyTagChanges(transactionId, add, remove)
        when (val locChange = ruleApps.locationChange()) {
            is LocationRuleChange.Set -> transactionLocationRepository.saveLocation(
                transactionId,
                locChange.latitude,
                locChange.longitude
            )
            LocationRuleChange.Clear -> transactionLocationRepository.deleteLocation(transactionId)
            null -> {}
        }
    }

    // ─── Balance update ───────────────────────────────────────────────────────

// ─── Balance update ───────────────────────────────────────────────────────

    private suspend fun processBalanceUpdate(
        input: DeferredBalanceInput,
        rowId: Long
    ) {
        // The transaction may have moved again since enqueue, including a merge
        // that invalidated its original short-mask mapping. Follow the saved row.
        val current = transactionRepository.getTransactionById(rowId) ?: return
        val parsed = input.forSavedTransaction(bankAccountMerges.resolve(input.account), current) ?: return
        val accountLast4 = parsed.accountLast4 ?: run {
            // Mobile-money wallets (eMola, M-Pesa Mozambique) have no per-account
            // number — the whole wallet is one account. Derive a service-level row
            // from the running balance so a full re-scan also creates it, matching
            // SmsTransactionProcessor.
            if (parsed.isMobileWallet && parsed.balance != null) {
                upsertWalletBalance(parsed, current, rowId)
            }
            return
        }

        val card = if (parsed.isFromCard) {
            cardRepository.cardForSms(
                bankName = parsed.bankName,
                cardLast4 = accountLast4,
                // The SMS's own type, like live SMS: a rule's type change is not the card's kind.
                type = input.account.type.toEntityType(),
                smsBody = parsed.smsBody,
                balance = parsed.balance,
                date = parsed.timestamp.toLocalDateTime()
            )
        } else null

        val targetAccount = when {
            card == null                                                 -> accountLast4
            card.cardType == CardType.CREDIT                             -> accountLast4
            card.cardType == CardType.DEBIT && card.accountLast4 != null -> card.accountLast4
            // A rule made this a credit movement: it still reaches the account, as on live SMS.
            parsed.type.toEntityType() == TransactionType.CREDIT         -> accountLast4
            else                                                         -> return
        }

        val isCreditCard = card?.cardType == CardType.CREDIT ||
                parsed.type.toEntityType() == TransactionType.CREDIT

        val existing = accountBalanceRepository.getLatestBalance(parsed.bankName, targetAccount)

        // A force resync may have wiped this account's rows; until a typed row exists
        // again, its type comes from the snapshot taken before the rebuild (#792). A
        // typed row wins, so a type the user sets while the resync runs is kept.
        // Balance math still starts from the rebuilt history (`existing`), never from
        // the pre-resync balance.
        val typed = existing?.takeIf { it.accountType != null }
            ?: accountsBeforeRebuild[parsed.bankName to targetAccount]
            ?: existing
        val resolvedIsCreditCard = BalanceCalculator.resolvedIsCreditCard(isCreditCard, typed)

        // A debit-style SMS on a credit card states what is available, not owed (#1697).
        // `input.account` keeps the parser's own type; `parsed` carries the saved one.
        val statedBalance = BalanceCalculator.statedBalanceOf(
            parsed.balance, input.account.type.toEntityType(), parsed.creditLimit != null, resolvedIsCreditCard
        )
        if (statedBalance == null && parsed.balance != null && rowId != -1L) {
            transactionRepository.clearBalanceAfter(rowId)
        }

        // The account keeps its own currency; a foreign-currency spend isn't
        // added to it (see BalanceCalculator.balanceAfter).
        val accountCurrency = existing?.currency
            ?: parsed.accountCurrency
            ?: parsed.currency
        // Moves from the balance just before this SMS in time, not the newest
        // row: the scan's parallel parsers save out of order (#982).
        val saved = accountBalanceRepository.insertSmsTransactionBalance(
            parsed.bankName, targetAccount, current.dateTime, rebuildStartedAt
        ) { before ->
            val newBalance = BalanceCalculator.balanceAfter(
                explicitBalance = statedBalance,
                // A loan account's balance is owed too: a payment lowers it (#792).
                isCreditCard = resolvedIsCreditCard || typed?.isLoan == true,
                transactionType = BalanceCalculator.ownLegType(
                    parsed.type.toEntityType(), current, parsed.bankName, targetAccount
                ),
                transactionAmount = parsed.amount,
                transactionCurrency = parsed.currency,
                accountCurrency = accountCurrency,
                currentBalance = before
            )

            // Credit-card SMS report the AVAILABLE limit, not the total. The UI derives
            // available = creditLimit − balance, so store total = available + outstanding
            // (the post-transaction balance). Falls back to the existing stored limit when
            // the SMS carries no limit. (#486)
            val resolvedCreditLimit = if (resolvedIsCreditCard && parsed.creditLimit != null) {
                parsed.creditLimit!! + newBalance
            } else {
                existing?.creditLimit
            }

            AccountBalanceEntity(
                bankName      = parsed.bankName,
                accountLast4  = targetAccount,
                balance       = newBalance,
                timestamp     = current.dateTime,
                transactionId = if (rowId != -1L) rowId else null,
                creditLimit   = resolvedCreditLimit,
                isCreditCard  = resolvedIsCreditCard,
                smsSource     = parsed.smsBody.take(500),
                sourceType    = "TRANSACTION",
                accountType   = BalanceCalculator.preservedAccountType(typed),
                currency      = accountCurrency,
                profileId     = existing?.profileId ?: ProfileEntity.PERSONAL_ID,
                alias         = existing?.alias,
                lowBalanceThreshold = existing?.lowBalanceThreshold
            ).withAccountFieldsOf(existing)
        }

        val logMsg = if (parsed.creditLimit != null) {
            "Saved balance/limit (${CurrencyFormatter.formatCurrency(parsed.creditLimit!!, parsed.currency, maskIfHidden = false)})"
        } else {
            "Saved balance (${CurrencyFormatter.formatCurrency(saved.balance, saved.currency, maskIfHidden = false)})"
        }
        Log.i(TAG, logMsg)
    }

    /**
     * Derives a single service-level account row for a mobile-money wallet
     * (eMola, M-Pesa Mozambique). No per-account number, never a card/credit —
     * keyed on bankName + [AccountBalanceEntity.WALLET_ACCOUNT_MARKER], balance
     * taken straight from the SMS. Mirrors SmsTransactionProcessor.upsertWalletBalance.
     */
    private suspend fun upsertWalletBalance(
        parsed: ParsedTransaction,
        entity: com.pennywiseai.tracker.data.database.entity.TransactionEntity,
        rowId: Long
    ) {
        val balance = parsed.balance ?: return
        if (accountBalanceRepository.manualAccountRejectsSmsBalance(
                parsed.bankName,
                AccountBalanceEntity.WALLET_ACCOUNT_MARKER,
                parsed.accountCurrency ?: parsed.currency
            )
        ) return
        val existing = accountBalanceRepository.getLatestBalance(
            parsed.bankName,
            AccountBalanceEntity.WALLET_ACCOUNT_MARKER
        )
        val balanceEntity = AccountBalanceEntity(
            bankName      = parsed.bankName,
            accountLast4  = AccountBalanceEntity.WALLET_ACCOUNT_MARKER,
            balance       = balance,
            timestamp     = entity.dateTime,
            transactionId = if (rowId != -1L) rowId else null,
            creditLimit   = null,
            isCreditCard  = false,
            smsSource     = parsed.smsBody.take(500),
            sourceType    = "TRANSACTION",
            accountType   = BalanceCalculator.preservedAccountType(existing),
            // The balance is in the account's currency, which can differ from the spend's.
            currency      = parsed.accountCurrency ?: parsed.currency,
            profileId     = existing?.profileId ?: ProfileEntity.PERSONAL_ID,
            alias         = existing?.alias,
            lowBalanceThreshold = existing?.lowBalanceThreshold
        ).withAccountFieldsOf(existing)
        accountBalanceRepository.insertBalance(balanceEntity)
        accountBalanceRepository.anchorManualBalanceToSms(
            parsed.bankName,
            AccountBalanceEntity.WALLET_ACCOUNT_MARKER,
            balance,
            balanceEntity.currency,
            entity.dateTime
        )
        Log.i(TAG, "Saved wallet balance for ${parsed.bankName}")
    }

    // ─── Unrecognized SMS batch ────────────────────────────────────────────────

    private suspend fun flushUnrecognizedAndCount(batch: ArrayList<SmsMessage>, stats: ProcessingStats) {
        val lost = flushUnrecognizedBatch(batch)
        if (lost > 0) {
            stats.unrecognised.addAndGet(-lost)
            stats.failed.addAndGet(lost)
        }
    }

    private suspend fun flushUnrecognizedBatch(batch: ArrayList<SmsMessage>): Int {
        fun SmsMessage.toRow() = UnrecognizedSmsEntity(
            sender     = sender,
            smsBody    = body,
            receivedAt = timestamp.toLocalDateTime()
        )
        val attempted = batch.size
        var lost = 0
        val (taught, others) = batch.partition(::matchesTaughtTemplate)
        try {
            unrecognizedSmsRepository.insertAll(others.map { it.toRow() })
            taught.forEach { sms ->
                val booked = transactionRepository.getAnyBySmsAround(
                    sms.body, sms.sender, sms.timestamp.toLocalDateTime(), UnrecognizedSmsRepository.REDELIVERY_WINDOW
                )
                if (booked == null) unrecognizedSmsRepository.insertOrRevive(sms.toRow())
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "Error storing unrecognized SMS batch: ${e.message}")
            lost = attempted
        }
        batch.clear()
        return lost
    }

    // ─── Cleanup ──────────────────────────────────────────────────────────────

    private suspend fun cleanUpAndFinalize(stats: ProcessingStats) {
        try { unrecognizedSmsRepository.cleanupOldEntries() }
        catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "Cleanup error: ${e.message}")
        }
        try {
            val smsDuplicates = cleanupSmsDuplicates()
            if (smsDuplicates > 0) {
                Log.i(TAG, "Removed $smsDuplicates duplicate rows of the same SMS")
            }
            val deletedDuplicates = cleanupExistingGPayDuplicates()
            if (deletedDuplicates > 0) {
                Log.i(TAG, "Cleaned up $deletedDuplicates existing GPay duplicate transactions")
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "GPay duplicate cleanup error: ${e.message}")
        }
        if (stats.saved.get() > 0) {
            try { llmRepository.updateSystemPrompt() }
            catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.e(TAG, "Prompt update error: ${e.message}")
            }
        }
    }

    /**
     * Earlier rescans could store one SMS twice when a parser fix changed its
     * amount (#886). Keep the oldest row — it carries the user's category, notes
     * and tags — repairing its amount from the newest read when the old one is a
     * known parser artifact, and remove the rest the same way GPay duplicates are
     * removed.
     */
    private suspend fun cleanupSmsDuplicates(): Int {
        var removed = 0
        transactionRepository.getActiveSmsDuplicateRows()
            .groupBy { it.smsBody to (it.smsSender ?: "") }
            .values
            .forEach { rows ->
                // Cluster into ±1 min windows and verify Inbox count so genuine identical-text
                // SMS received at different times (or multiple within seconds) are never collapsed.
                val sorted = rows.sortedBy { it.dateTime }
                val clusters = mutableListOf<MutableList<com.pennywiseai.tracker.data.database.entity.TransactionEntity>>()
                for (row in sorted) {
                    val lastCluster = clusters.lastOrNull()
                    if (lastCluster != null &&
                        kotlin.math.abs(java.time.Duration.between(lastCluster.last().dateTime, row.dateTime).seconds) <= 60
                    ) {
                        lastCluster.add(row)
                    } else {
                        clusters.add(mutableListOf(row))
                    }
                }
                clusters.filter { it.size > 1 }.forEach { group ->
                    val sender = group.first().smsSender
                    val body = group.first().smsBody ?: return@forEach
                    val zone = java.time.ZoneId.systemDefault()
                    val minMs = group.minOf { it.dateTime }.atZone(zone).toInstant().toEpochMilli() - 60_000L
                    val maxMs = group.maxOf { it.dateTime }.atZone(zone).toInstant().toEpochMilli() + 60_000L
                    val inboxCount = countMatchingInboxSms(sender, body, minMs, maxMs)
                    if (inboxCount < 0 || inboxCount >= group.size) return@forEach

                    val toRemoveCount = group.size - maxOf(1, inboxCount)
                    val keep = group.minBy { it.id }
                    val newest = group.maxBy { it.id }
                    database.withTransaction {
                        if (!isTxFrozen(keep) && TransactionDeduplication.isParseArtifact(keep, newest)) {
                            transactionRepository.correctParsedAmount(keep, newest)
                        }
                        group.filter { it.id != keep.id && !isTxFrozen(it) }
                            .sortedByDescending { it.id }
                            .take(toRemoveCount)
                            .forEach { dup ->
                                if (!deleteDuplicateAndRefund(database, transactionRepository, accountBalanceRepository, dup.id, keep.id)) return@forEach
                                ruleRepository.deleteRuleApplicationsForTransaction(dup.id.toString())
                                removed++
                            }
                    }
                }
            }
        return removed
    }

    private fun countMatchingInboxSms(sender: String?, body: String, startMs: Long, endMs: Long): Int {
        return try {
            var count = 0
            val selection = buildString {
                append("${Telephony.Sms.TYPE} = ? AND ${Telephony.Sms.DATE} BETWEEN ? AND ? AND ${Telephony.Sms.BODY} = ?")
                if (sender != null) append(" AND ${Telephony.Sms.ADDRESS} = ?")
            }
            val args = buildList {
                add(Telephony.Sms.MESSAGE_TYPE_INBOX.toString())
                add(startMs.toString())
                add(endMs.toString())
                add(body)
                if (sender != null) add(sender)
            }.toTypedArray()
            applicationContext.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf(Telephony.Sms._ID),
                selection,
                args,
                null
            )?.use { c ->
                count = c.count
            } ?: return -1
            count
        } catch (_: Exception) {
            -1
        }
    }

    private suspend fun cleanupExistingGPayDuplicates(): Int {
        val duplicates = transactionRepository.findGPayDuplicatesForCleanup()
        var removed = 0
        duplicates.forEach { (id, keeperId) ->
            if (!deleteDuplicateAndRefund(database, transactionRepository, accountBalanceRepository, id, keeperId)) return@forEach
            ruleRepository.deleteRuleApplicationsForTransaction(id.toString())
            removed++
        }

        prunePhantomGPayAccounts()
        return removed
    }

    /**
     * Remove the phantom account GPay dedup leaves behind (#456). GPay P2P is attributed
     * to the partner bank ("State Bank of India"); once its transactions are deduped away
     * against the real bank's SMS, balance rows that were never linked to a transaction
     * (transaction_id NULL) survive [deleteBalancesForTransaction] and surface as an
     * account with an inflated balance but no transactions.
     *
     * Sweep the partner-bank accounts and delete any that is purely a residue. The
     * per-account qualification and delete run atomically in a single DB transaction
     * (see [AccountBalanceRepository.deletePhantomGPayAccountIfQualifies]) so a
     * concurrent real-time balance insert can't be erased between the check and the
     * delete. Also cleans phantoms that predate this fix, not just fresh ones.
     */
    private suspend fun prunePhantomGPayAccounts() {
        val partnerBank = GPAY_PARTNER_BANK
        accountBalanceRepository.getAccountLast4sForBank(partnerBank).forEach { account ->
            val removed = accountBalanceRepository.deletePhantomGPayAccountIfQualifies(partnerBank, account)
            if (removed > 0) {
                Log.i(TAG, "Removed phantom GPay account ($removed orphaned balance rows)")
            }
        }
    }

    // ─── Progress ─────────────────────────────────────────────────────────────

    private var lastForegroundUpdateMs = 0L

    private suspend fun reportProgress(stats: ProcessingStats) {
        try {
            val p   = stats.processed.get()
            val mps = stats.msgPerSec()
            val eta = stats.etaSec()
            val remainingMs = eta * TimeConstants.MILLIS_PER_SECOND
            setProgress(workDataOf(
                PROGRESS_TOTAL                    to stats.total,
                PROGRESS_PROCESSED                to p,
                PROGRESS_PARSED                   to stats.parsed.get(),
                PROGRESS_SAVED                    to stats.saved.get(),
                PROGRESS_BLOCKED                  to stats.blocked.get(),
                PROGRESS_TIME_ELAPSED             to stats.elapsedMs(),
                PROGRESS_ESTIMATED_TIME_REMAINING to remainingMs,
                PROGRESS_ETA_SECONDS              to eta,
                PROGRESS_MSG_PER_SEC              to mps,
                PROGRESS_CURRENT_BATCH            to p,
                PROGRESS_TOTAL_BATCHES            to stats.total
            ))
            val nowMs = System.currentTimeMillis()
            if (nowMs - lastForegroundUpdateMs >= 750L || p == 1 || p == stats.total) {
                lastForegroundUpdateMs = nowMs
                runCatching {
                    setForeground(
                        ScanNotificationHelper.createForegroundInfo(
                            context = applicationContext,
                            workId = id,
                            notificationId = ScanNotificationHelper.SMS_NOTIFICATION_ID,
                            title = applicationContext.getString(R.string.sms_scan_title),
                            processed = p,
                            total = stats.total,
                            estimatedRemainingMs = remainingMs
                        )
                    )
                }
            }
        } catch (_: Exception) {}
    }

    // ─── SMS / RCS reading (streaming) ─────────────────────────────────────────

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

    /** Fast COUNT-only query — reads zero message bodies. */
    private suspend fun countSmsMessages(scanStartTime: Long): Int {
        var count = 0
        try {
            applicationContext.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf("COUNT(*)"),
                "${Telephony.Sms.TYPE} = ? AND ${Telephony.Sms.DATE} >= ?",
                arrayOf(Telephony.Sms.MESSAGE_TYPE_INBOX.toString(), scanStartTime.toString()),
                null
            )?.use { c ->
                if (c.moveToFirst()) count = c.getInt(0)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error counting SMS", e)
        }
        return count
    }

    /** Robust query for RCS messages. */
    private suspend fun countRcsMessages(scanStartSeconds: Long): Int {
        try {
            applicationContext.contentResolver.query(
                "content://mms".toUri(),
                arrayOf("COUNT(*)"),
                "date >= ? AND tr_id LIKE 'proto:%'",
                arrayOf(scanStartSeconds.toString()),
                null
            )?.use { c ->
                if (c.moveToFirst()) {
                    return c.getInt(0)
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "Fast RCS count failed, falling back to cursor iteration: ${e.message}")
        }

        var count = 0
        try {
            applicationContext.contentResolver.query(
                "content://mms".toUri(),
                arrayOf("tr_id"),
                "date >= ?",
                arrayOf(scanStartSeconds.toString()),
                null
            )?.use { c ->
                val trIdIdx = c.getColumnIndex("tr_id")
                if (trIdIdx >= 0) {
                    while (c.moveToNext()) {
                        val trId = c.getString(trIdIdx)
                        if (trId != null && trId.startsWith("proto:")) {
                            count++
                        }
                    }
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "Error counting RCS via fallback scan", e)
        }
        return count
    }

    /** Streams SMS cursor rows directly into the feed channel — no intermediate list. */
    private suspend fun streamSmsToChannel(
        feed: SendChannel<SmsMessage>,
        scanStartTime: Long,
        feedError: AtomicReference<Exception?>
    ) {
        var count = 0
        try {
            applicationContext.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                SMS_PROJECTION,
                "${Telephony.Sms.TYPE} = ? AND ${Telephony.Sms.DATE} >= ?",
                arrayOf(Telephony.Sms.MESSAGE_TYPE_INBOX.toString(), scanStartTime.toString()),
                "${Telephony.Sms.DATE} ASC"
            )?.use { c ->
                val idIdx      = c.getColumnIndexOrThrow(Telephony.Sms._ID)
                val addressIdx = c.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
                val dateIdx    = c.getColumnIndexOrThrow(Telephony.Sms.DATE)
                val bodyIdx    = c.getColumnIndexOrThrow(Telephony.Sms.BODY)
                val typeIdx    = c.getColumnIndexOrThrow(Telephony.Sms.TYPE)
                while (c.moveToNext()) {
                    feed.send(SmsMessage(
                        id        = c.getLong(idIdx),
                        sender    = c.getString(addressIdx) ?: "",
                        timestamp = c.getLong(dateIdx),
                        body      = c.getString(bodyIdx) ?: "",
                        type      = c.getInt(typeIdx)
                    ))
                    count++
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "Error streaming SMS", e)
            feedError.compareAndSet(null, e)
        }
        Log.i(TAG, "Streamed $count SMS messages to pipeline")
    }

    /** Streams RCS messages into the feed channel. */
    private suspend fun streamRcsToChannel(
        feed: SendChannel<SmsMessage>,
        scanStartSeconds: Long,
        stats: ProcessingStats,
        feedError: AtomicReference<Exception?>
    ) {
        var count = 0
        try {
            applicationContext.contentResolver.query(
                "content://mms".toUri(),
                arrayOf("_id", "thread_id", "date", "tr_id", "m_id"),
                "date >= ?",
                arrayOf(scanStartSeconds.toString()),
                // Oldest first like the SMS feed, so a balance row seldom lands
                // before rows already saved and has to move them (#982).
                "date ASC"
            )?.use { c ->
                while (c.moveToNext()) {
                    try {
                        val messageId = c.getLong(c.getColumnIndexOrThrow("_id"))
                        val date      = c.getLong(c.getColumnIndexOrThrow("date"))
                        val trId      = c.getColumnIndex("tr_id").takeIf { it >= 0 }
                            ?.let { c.getString(it) } ?: continue
                        if (!trId.startsWith("proto:")) continue

                        val sender = extractRcsSender(trId) ?: continue
                        var text = getRcsMessageText(messageId) ?: continue
                        if (text.trim().startsWith("{")) text = extractTextFromRcsJson(text) ?: continue

                        feed.send(SmsMessage(messageId, sender, date * 1000, text, Telephony.Sms.MESSAGE_TYPE_INBOX, isRcs = true))
                        count++
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        stats.notRead.incrementAndGet()
                    }
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "Error streaming RCS", e)
            if (e is SecurityException) feedError.compareAndSet(null, e)
        }
        Log.i(TAG, "Streamed $count RCS messages to pipeline")
    }

    // ─── RCS helpers ──────────────────────────────────────────────────────────

    private fun extractRcsSender(trId: String): String? = try {
        val decoded = String(android.util.Base64.decode(trId.removePrefix("proto:"), android.util.Base64.DEFAULT))
        Regex("""([a-z_]+)_[a-z0-9]+_agent@rbm\.goog""").find(decoded)?.let { m ->
            return m.groupValues[1].split("_")
                .joinToString(" ") { if (it.isNotEmpty()) it.substring(0, 1).uppercase() + it.substring(1) else it }
        }
        Regex("""[\x12\x1a][\x00-\x20]([A-Za-z][A-Za-z\s]+)""").find(decoded)?.let { m ->
            val name = m.groupValues[1].trim()
            if (name.length in 4..49) return name
        }
        null
    } catch (_: Exception) { null }

    private fun getRcsMessageText(messageId: Long): String? = try {
        applicationContext.contentResolver.query(
            "content://mms/part".toUri(), null, "mid = ?", arrayOf(messageId.toString()), null
        )?.use { c ->
            while (c.moveToNext()) {
                val ct = c.getColumnIndex("ct").takeIf { it >= 0 }?.let { c.getString(it) } ?: continue
                if (!ct.startsWith("text/") && ct != "application/smil") continue
                c.getColumnIndex("text").takeIf { it >= 0 }?.let { idx ->
                    c.getString(idx)?.takeIf { it.isNotEmpty() }?.let { return it }
                }
                val partId = c.getLong(c.getColumnIndexOrThrow("_id"))
                try {
                    applicationContext.contentResolver
                        .openInputStream("content://mms/part/$partId".toUri())
                        ?.bufferedReader()?.use { it.readText() }
                        ?.takeIf { it.isNotEmpty() }?.let { return it }
                } catch (_: Exception) {}
            }
            null
        }
    } catch (_: Exception) { null }

    private fun extractTextFromRcsJson(json: String): String? = try {
        val obj = org.json.JSONObject(json)
        obj.optString("text").takeIf { it.isNotEmpty() }
            ?: obj.optJSONObject("message")?.optString("text")?.takeIf { it.isNotEmpty() }
            ?: run {
                val texts    = mutableListOf<String>()
                val skipKeys = setOf("media", "suggestions", "postback", "urlAction")
                val textKeys = listOf("text", "message", "body", "title", "description", "content", "caption")
                fun extract(any: Any?, depth: Int = 0) {
                    if (depth > 10) return
                    when (any) {
                        is org.json.JSONObject -> {
                            textKeys.forEach { k ->
                                any.optString(k).takeIf { it.isNotEmpty() && !it.startsWith("{") }
                                    ?.let { texts.add(it) }
                            }
                            any.keys().forEach { k ->
                                if (k !in skipKeys) try { extract(any.get(k), depth + 1) } catch (_: Exception) {}
                            }
                        }
                        is org.json.JSONArray -> for (i in 0 until any.length()) extract(any.get(i), depth + 1)
                    }
                }
                extract(obj)
                texts.distinct().joinToString(" | ").takeIf { it.isNotEmpty() }
            }
    } catch (_: Exception) { json }

    // ─── Logging ──────────────────────────────────────────────────────────────

    private fun buildSummary(stats: ProcessingStats, elapsedMs: Long) = """
        ┌─────── SMS Worker Complete ──────────────────
        │  Total     : ${stats.total}
        │  Processed : ${stats.processed.get()}
        │  Parsed    : ${stats.parsed.get()}
        │  Saved     : ${stats.saved.get()}
        │  Duplicates: ${stats.duplicates.get()}
        │  Elapsed   : ${elapsedMs}ms
        │  Speed     : ${"%.1f".format(stats.msgPerSec())} msg/s
        └──────────────────────────────────────────────
    """.trimIndent()
}

/**
 * [TransactionRepository.deleteDuplicate] plus the balance shift a user delete gets (#1543),
 * and dropping derived balance rows (keeping any bank-stated balance row).
 */
internal suspend fun deleteDuplicateAndRefund(
    database: PennyWiseDatabase,
    transactionRepository: TransactionRepository,
    accountBalanceRepository: AccountBalanceRepository,
    id: Long,
    keeperId: Long
): Boolean = database.withTransaction {
    val dup = transactionRepository.getTransactionById(id) ?: return@withTransaction false
    if (dup.isDeleted) return@withTransaction false
    val refund = accountBalanceRepository.duplicateToRefund(dup)
    accountBalanceRepository.pinManualOpenings(dup)
    if (!transactionRepository.deleteDuplicate(id, keeperId)) return@withTransaction false
    if (refund != null) accountBalanceRepository.applyDeleteBalanceShift(refund)
    if (dup.balanceAfter == null) accountBalanceRepository.deleteBalancesForTransaction(id)
    true
}
