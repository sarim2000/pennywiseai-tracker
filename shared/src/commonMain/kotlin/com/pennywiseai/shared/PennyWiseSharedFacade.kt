package com.pennywiseai.shared

import androidx.room3.withReadTransaction
import androidx.room3.withWriteTransaction
import com.pennywiseai.shared.data.SharedDataGraph
import com.pennywiseai.shared.data.SharedLedgerScope
import com.pennywiseai.shared.data.backup.SharedBackupExport
import com.pennywiseai.shared.data.backup.SharedBackupMergeResult
import com.pennywiseai.shared.data.backup.SharedBackupRestoreResult
import com.pennywiseai.shared.data.backup.SharedBackupSnapshot
import com.pennywiseai.shared.data.backup.toSnapshot
import com.pennywiseai.shared.data.backup.toTables
import com.pennywiseai.shared.data.local.dao.SharedBulkTransactionAction
import com.pennywiseai.shared.data.local.dao.SharedBulkTransactionResult
import com.pennywiseai.shared.data.local.dao.SharedRuleHistoryItem
import com.pennywiseai.shared.data.local.dao.SharedRuleUsage
import com.pennywiseai.shared.data.local.dao.TransactionGoneException
import com.pennywiseai.shared.data.local.entity.SharedAccountCaptureAliasEntity
import com.pennywiseai.shared.data.local.entity.SharedBudgetCategoryEntity
import com.pennywiseai.shared.data.local.entity.SharedBudgetEntity
import com.pennywiseai.shared.data.local.entity.SharedCategoryEntity
import com.pennywiseai.shared.data.local.entity.SharedExchangeRateEntity
import com.pennywiseai.shared.data.local.entity.SharedGoalContributionEntity
import com.pennywiseai.shared.data.local.entity.SharedGoalEntity
import com.pennywiseai.shared.data.local.entity.SharedLoanEntity
import com.pennywiseai.shared.data.local.entity.SharedLoanPaymentEntity
import com.pennywiseai.shared.data.local.entity.SharedMerchantAliasEntity
import com.pennywiseai.shared.data.local.entity.SharedSubscriptionEntity
import com.pennywiseai.shared.data.local.entity.SharedTripEntity
import com.pennywiseai.shared.data.local.entity.SharedUnrecognizedSmsEntity
import com.pennywiseai.shared.data.local.entity.accountSupportsLowBalanceAlert
import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.model.SharedTransactionSplit
import com.pennywiseai.shared.data.repository.mapper.toDomain
import com.pennywiseai.shared.data.repository.mapper.toEntity
import com.pennywiseai.shared.data.statement.SharedParsedStatementTransaction
import com.pennywiseai.shared.data.statement.SharedStatementBalanceCheck
import com.pennywiseai.shared.data.statement.SharedStatementImportResult
import com.pennywiseai.shared.data.statement.SharedStatementPreview
import com.pennywiseai.shared.data.util.currentTimeMillis
import com.pennywiseai.shared.domain.cards.CardCreditCorrectionReview
import com.pennywiseai.shared.domain.cards.CardStatementPayments
import com.pennywiseai.shared.domain.cards.CardStatementSettings
import com.pennywiseai.shared.domain.cards.ReportedCardCredit
import com.pennywiseai.shared.domain.cards.SharedCardStatementPaymentCandidate
import com.pennywiseai.shared.domain.cards.SharedCardStatementStatus
import com.pennywiseai.shared.domain.cards.parseCardCreditEvidence
import com.pennywiseai.shared.domain.categories.CategoryHierarchy
import com.pennywiseai.shared.domain.categories.RelayCategoryAuthorizationExpired
import com.pennywiseai.shared.domain.categories.SharedRelayCategoryDraft
import com.pennywiseai.shared.domain.categories.SharedRelayCategoryWriteResult
import com.pennywiseai.shared.domain.chat.ChatAssistant
import com.pennywiseai.shared.domain.chat.ChatToolResult
import com.pennywiseai.shared.domain.chat.PendingChatAction
import com.pennywiseai.shared.domain.goals.InvalidGoalException
import com.pennywiseai.shared.domain.goals.SavingsGoals
import com.pennywiseai.shared.domain.loans.InvalidLoanException
import com.pennywiseai.shared.domain.loans.Loans
import com.pennywiseai.shared.domain.mapping.SharedCategoryMapping
import com.pennywiseai.shared.domain.merchants.MerchantAliasNames
import com.pennywiseai.shared.domain.merchants.RelayMerchantAliasAuthorizationExpired
import com.pennywiseai.shared.domain.merchants.SharedRelayMerchantAliasChange
import com.pennywiseai.shared.domain.merchants.SharedRelayMerchantAliasDraft
import com.pennywiseai.shared.domain.merchants.SharedRelayMerchantAliasEntry
import com.pennywiseai.shared.domain.merchants.SharedRelayMerchantAliasReviewItem
import com.pennywiseai.shared.domain.merchants.SharedRelayMerchantAliasWriteResult
import com.pennywiseai.shared.domain.merchants.validateRelayMerchantAliasChanges
import com.pennywiseai.shared.domain.money.BudgetBucketKey
import com.pennywiseai.shared.domain.money.BudgetCycles
import com.pennywiseai.shared.domain.money.BudgetSpending
import com.pennywiseai.shared.domain.money.CurrencyConverter
import com.pennywiseai.shared.domain.money.CurrencyTotal
import com.pennywiseai.shared.domain.money.InvalidSplitException
import com.pennywiseai.shared.domain.money.MoneyTotals
import com.pennywiseai.shared.domain.money.PaydayLedger
import com.pennywiseai.shared.domain.money.PaydayProjectionRow
import com.pennywiseai.shared.domain.money.PeriodSpending
import com.pennywiseai.shared.domain.money.PeriodTotals
import com.pennywiseai.shared.domain.money.SafeToSpend
import com.pennywiseai.shared.domain.money.SafeToSpendAccountIdentity
import com.pennywiseai.shared.domain.money.SafeToSpendSnapshot
import com.pennywiseai.shared.domain.money.SpendingPeriod
import com.pennywiseai.shared.domain.money.SubscriptionCadence
import com.pennywiseai.shared.domain.money.SubscriptionRecognition
import com.pennywiseai.shared.domain.money.TransactionSplits
import com.pennywiseai.shared.domain.money.toItem
import com.pennywiseai.shared.domain.reimbursements.Reimbursements
import com.pennywiseai.shared.domain.review.ReviewedBudgetEdits
import com.pennywiseai.shared.domain.review.ReviewedMerchantCategories
import com.pennywiseai.shared.domain.review.ReviewedTransactionEdits
import com.pennywiseai.shared.domain.review.SharedReviewedGoalEdits
import com.pennywiseai.shared.domain.review.SharedReviewedRuleEdits
import com.pennywiseai.shared.domain.rules.RuleAccountIdentity
import com.pennywiseai.shared.domain.rules.RuleCalendarTime
import com.pennywiseai.shared.domain.rules.SharedRuleEvaluator
import com.pennywiseai.shared.domain.rules.withCategoryReferencesRenamed
import com.pennywiseai.shared.domain.tags.Tags
import com.pennywiseai.shared.domain.trips.InvalidTripException
import com.pennywiseai.shared.domain.trips.Trips
import com.pennywiseai.shared.domain.usecase.AiSmsReading
import com.pennywiseai.shared.domain.usecase.BankSmsImportResult
import com.pennywiseai.shared.domain.usecase.BillSharing
import com.pennywiseai.shared.domain.usecase.CreateManualTransactionUseCase
import com.pennywiseai.shared.domain.usecase.IgnoredSmsAccount
import com.pennywiseai.shared.domain.usecase.ImportBankSmsUseCase
import com.pennywiseai.shared.domain.usecase.ImportStatementUseCase
import com.pennywiseai.shared.domain.usecase.ManualTransactionInput
import com.pennywiseai.shared.domain.usecase.PlanningLinks
import com.pennywiseai.shared.domain.usecase.TransactionMutationResult
import com.pennywiseai.shared.domain.usecase.TransferAccount
import com.pennywiseai.shared.domain.usecase.TransferInput
import com.pennywiseai.shared.domain.usecase.TransferUseCase
import com.pennywiseai.shared.domain.usecase.UpdateManualTransactionUseCase
import com.pennywiseai.shared.domain.usecase.readUnrecognizedSms
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json

data class SharedCategoryItem(
    val id: Long,
    val name: String,
    val colorHex: String,
    val isSystem: Boolean,
    val isIncome: Boolean,
    val displayOrder: Int,
    val parentId: Long? = null
)

data class SharedBudgetItem(
    val id: Long,
    val name: String,
    val limitMinor: Long,
    val spentMinor: Long,
    val periodType: String,
    val groupType: String,
    val currency: String,
    val isActive: Boolean,
    val categoryBreakdowns: List<SharedBudgetCategoryBreakdown>,
    /** The budget's own period, so its label names that period, not today's month. */
    val startEpochMillis: Long = 0,
    val endEpochMillis: Long = 0,
    val baseLimitMinor: Long = limitMinor,
    val rolloverMinor: Long = 0,
    val repeatAnchor: Int? = null,
    val rolloverEnabled: Boolean = false,
    val weekendRegion: String = ""
) {
    val percentUsed: Int get() = if (limitMinor == 0L && rolloverMinor < 0) 100 else MoneyTotals.percentUsed(spentMinor, limitMinor)
}

data class SharedBudgetCategoryBreakdown(
    val categoryName: String,
    val limitMinor: Long,
    val spentMinor: Long,
    val matchType: String? = null
) {
    val percentUsed: Int get() = MoneyTotals.percentUsed(spentMinor, limitMinor)
}

data class SharedAccountItem(
    val bankName: String,
    val accountLast4: String,
    val balanceMinor: Long,
    val currency: String,
    val accountType: String?,
    val isCreditCard: Boolean,
    val lastUpdatedEpochMillis: Long,
    val lowBalanceThresholdMinor: Long? = null
) {
    val supportsLowBalanceAlert: Boolean get() = accountSupportsLowBalanceAlert(isCreditCard, accountType)
}

data class SharedRateQuote(
    val currency: String,
    val rateMicros: Long,
    val updatedAtEpochMillis: Long,
    val expiresAtEpochMillis: Long,
    val isManual: Boolean
)

data class SharedBalanceCheckpoint(
    val id: Long,
    val balanceMinor: Long,
    val currency: String,
    val timestampEpochMillis: Long
)

data class SharedRateQuote(
    val currency: String,
    val rateMicros: Long,
    val updatedAtEpochMillis: Long,
    val expiresAtEpochMillis: Long,
    val isManual: Boolean
)

data class SharedBalanceCheckpoint(
    val id: Long,
    val balanceMinor: Long,
    val currency: String,
    val timestampEpochMillis: Long
)

data class SharedCardItem(
    val id: Long,
    val cardLast4: String,
    val cardType: String,
    val bankName: String,
    val accountLast4: String?,
    val isActive: Boolean,
    val lastBalanceMinor: Long?,
    val currency: String,
    val statementSettings: CardStatementSettings = CardStatementSettings(),
    val reportedCredit: ReportedCardCredit? = null
)

data class SharedRuleItem(
    val id: String,
    val name: String,
    val conditionsJson: String,
    val actionsJson: String,
    val isEnabled: Boolean,
    val priority: Int
)

data class SharedSubscriptionItem(
    val id: Long,
    val merchantName: String,
    val amountMinor: Long,
    val category: String?,
    val currency: String,
    val state: String,
    val nextPaymentEpochMillis: Long?,
    val createdAtEpochMillis: Long,
    val billingCadence: String? = null,
    val billingAnchorDay: Int? = null,
    val automaticallyMatch: Boolean = false,
    val lastPaidAtEpochMillis: Long? = null,
    val updatedAtEpochMillis: Long = createdAtEpochMillis,
    val direction: String = "EXPENSE"
)

data class SharedSpendingInsightLedger(
    val transactions: List<SharedRecentTransactionItem>,
    val categories: List<SharedCategoryItem>,
    val trackedPayments: List<SharedSubscriptionItem>
)

data class SharedHomeSnapshot(
    val categories: List<String>,
    val recentTransactions: List<SharedRecentTransactionItem>,
    val transactionCount: Int,
    val subscriptionCount: Int,
    val budgetCount: Int,
    val accountCount: Int,
    val lastImportImported: Int = 0,
    val lastImportParsed: Int = 0,
    val lastImportSkipped: Int = 0,
    val lastError: String? = null
)

data class SharedRecentTransactionItem(
    val transactionId: Long,
    val merchantName: String,
    val category: String,
    val amountMinor: Long,
    val currency: String,
    val transactionType: String,
    val occurredAtEpochMillis: Long,
    val note: String?,
    val bankName: String?,
    val accountLast4: String?,
    /** INCOME that gives back an earlier expense ([com.pennywiseai.shared.domain.money.PeriodSpending]). */
    val isRefund: Boolean = false,
    /** Left out of every spending and income figure; still in the history and the balance. */
    val excludedFromAnalytics: Boolean = false,
    /**
     * The categories [amountMinor] is split across, in [currency]; empty when it isn't split.
     * Category figures count these parts ([com.pennywiseai.shared.domain.money.PeriodSpending.categoryRows]);
     * totals count the row once.
     */
    val splits: List<SharedTransactionSplit> = emptyList(),
    /** Shared by the two legs of a transfer between the user's accounts; null on any other row. */
    val transferPairId: String? = null,
    /** On a transfer leg: the side the money arrives on. */
    val isTransferIn: Boolean = false,
    /**
     * PENDING while someone still owes this back, REIMBURSED once they paid; null when it isn't a
     * reimbursable expense ([com.pennywiseai.shared.domain.reimbursements.Reimbursements]).
     */
    val reimbursementStatus: String? = null,
    val billShareMinor: Long = 0,
    val billRepaymentMinor: Long = 0
)

data class SharedWebhookTransaction(val item: SharedRecentTransactionItem, val updatedAtEpochMillis: Long)

data class SharedWebhookLedger(
    val transactions: List<SharedWebhookTransaction>,
    val budgets: List<SharedBudgetItem>,
    val accounts: List<SharedAccountItem>,
    val subscriptions: List<SharedSubscriptionItem>,
    val liveTransactionIds: List<Long>
)

/** A tag and how many live transactions carry it. */
data class SharedTagItem(
    val id: Long,
    val name: String,
    val transactionCount: Int
)

/**
 * A trip and what it cost: [spent] has one line per currency, never added across them ([Trips]).
 * [startEpochMillis] and [endEpochMillis] are its first and last days (both included) as
 * midnight UTC of each date, so they name the same days in any time zone; both null when it has
 * no dates.
 */
data class SharedTripItem(
    val id: Long,
    val uid: String,
    val name: String,
    val note: String?,
    val startEpochMillis: Long?,
    val endEpochMillis: Long?,
    val transactionCount: Int,
    val spent: List<CurrencyTotal>,
    val automaticAssignment: Boolean = false
)

/** The trip a transaction is in, by name. */
data class SharedTripRef(val id: Long, val name: String)

/** A transfer between the user's own accounts, as its two legs record it. */
data class SharedTransferItem(
    val amountMinor: Long,
    val currency: String,
    val occurredAtEpochMillis: Long,
    val note: String?,
    val fromBankName: String,
    val fromAccountLast4: String,
    val toBankName: String,
    val toAccountLast4: String
)

/**
 * A bank text no parser could read, waiting for the user to add or dismiss it. The fields after
 * [receivedAtEpochMillis] are what reading it again found, to start the Add with; any can be null.
 */
data class SharedUnrecognizedSmsItem(
    val id: Long,
    /** As the Shortcut gave it; empty when it gave none. */
    val sender: String,
    val body: String,
    val receivedAtEpochMillis: Long,
    val bankName: String?,
    val amountMinor: Long?,
    val currency: String?,
    val transactionType: String?,
    val merchantName: String?,
    val category: String?,
    val accountLast4: String?
)

/**
 * A savings goal, in its one [currency]. [savedMinor] is [alreadySavedMinor] plus every
 * contribution; [progress] is how far that is toward [targetMinor], from 0 to 1.
 */
data class SharedGoalItem(
    val id: Long,
    val uid: String,
    val name: String,
    val targetMinor: Long,
    val currency: String,
    val alreadySavedMinor: Long,
    val savedMinor: Long,
    val progress: Double,
    val dueEpochMillis: Long?,
    val isArchived: Boolean,
    val contributionCount: Int,
    val createdAtEpochMillis: Long
)

/** Money put toward a goal (positive) or taken out (negative), in the goal's [currency]. */
data class SharedGoalContributionItem(
    val id: Long,
    val goalId: Long,
    val amountMinor: Long,
    val currency: String,
    val occurredAtEpochMillis: Long,
    val note: String?,
    val transactionId: Long? = null
)

/**
 * Money lent ([isLent]: owed to me) or borrowed (I owe), in its one [currency]. [remainingMinor]
 * is [amountMinor] minus every payment; the loan [isSettled] when nothing is left.
 */
data class SharedLoanItem(
    val id: Long,
    val uid: String,
    val personName: String,
    val isLent: Boolean,
    val amountMinor: Long,
    val currency: String,
    val paidMinor: Long,
    val remainingMinor: Long,
    val isSettled: Boolean,
    val note: String?,
    val occurredAtEpochMillis: Long,
    val paymentCount: Int,
    /** When the last payment was made, or null before any. */
    val lastPaymentEpochMillis: Long?,
    val isArchived: Boolean = false
)

/** Money paid back on a loan, above zero and in the loan's [currency]. */
data class SharedLoanPaymentItem(
    val id: Long,
    val loanId: Long,
    val amountMinor: Long,
    val currency: String,
    val occurredAtEpochMillis: Long,
    val note: String?,
    val transactionId: Long? = null
)

class PennyWiseSharedFacade private constructor(private val scope: SharedLedgerScope) {
    constructor() : this(SharedDataGraph.scope(SharedDataGraph.activeProfileId()))

    val profileId: String get() = scope.profileId
    val isCurrentProfileScope: Boolean get() = scope.available

    fun planningLinks(): PlanningLinks = PlanningLinks(scope)

    fun billSharing(): BillSharing = BillSharing(scope)
    fun reviewedTransactionEdits(): ReviewedTransactionEdits = ReviewedTransactionEdits(scope)

    fun reviewedBudgetEdits(): ReviewedBudgetEdits = ReviewedBudgetEdits(scope)

    fun reviewedMerchantCategories(): ReviewedMerchantCategories = ReviewedMerchantCategories(scope)

    fun reviewedGoalEdits(): SharedReviewedGoalEdits = SharedReviewedGoalEdits(scope)

    fun reviewedRuleEdits(): SharedReviewedRuleEdits = SharedReviewedRuleEdits(scope)

    internal val ledgerScope: SharedLedgerScope get() = scope

    companion object {
        private val facades = MutableStateFlow<Map<String, PennyWiseSharedFacade>>(emptyMap())

        val shared: PennyWiseSharedFacade get() = facadeForProfile(SharedDataGraph.activeProfileId())

        fun facadeForProfile(profileId: String): PennyWiseSharedFacade {
            while (true) {
                val scope = SharedDataGraph.scope(profileId)
                val key = scope.profileId
                val current = facades.value
                if (!SharedDataGraph.isCurrent(scope)) continue
                current[key]?.takeIf { it.scope === scope }?.let { return it }
                val proposed = PennyWiseSharedFacade(scope)
                if (facades.compareAndSet(current, current + (key to proposed))) return proposed
            }
        }

        fun selectProfile(profileId: String) {
            SharedDataGraph.selectProfile(profileId)
        }

        fun fenceProfile(profileId: String) {
            SharedDataGraph.scope(profileId).fence()
        }
    }

    private val graph get() = scope.graph()
    private val createUseCase by lazy { CreateManualTransactionUseCase(graph.transactionRepository) }
    private val updateUseCase by lazy { UpdateManualTransactionUseCase(graph.transactionRepository) }
    private val transferUseCase by lazy { TransferUseCase(graph.transactionRepository) }
    private val importStatementUseCase by lazy {
        val database = graph.database
        val ledger = database.ledgerDao()
        ImportStatementUseCase(
            graph.transactionRepository,
            graph.ruleRepository,
            graph.merchantMappingRepository,
            graph.categoryRepository,
            references = { reference -> ledger.statementReferenceRows(reference).map { it.toDomain() } },
            write = { candidates, now -> ledger.commitStatement(candidates, now, database.tagDao()) }
        )
    }

    private val importBankSmsUseCase by lazy {
        val database = graph.database
        val ledger = database.ledgerDao()
        ImportBankSmsUseCase(
            graph.transactionRepository,
            graph.accountRepository,
            graph.merchantMappingRepository,
            graph.ruleRepository,
            graph.categoryRepository,
            captureAlias = ledger::routeBankAccountCapture,
            write = { transaction, body, application, credit ->
                ledger.insert(
                    transaction.toEntity(), opensAccount = false, now = currentTimeMillis(), resolvesUnrecognizedSmsId = null,
                    sourceSmsBody = body, application = application, reportedCredit = credit, tagDao = database.tagDao()
                )
            }
        )
    }

    @Throws(Exception::class)
    suspend fun prepareProfile() = withContext(Dispatchers.Default) { graph.initialize() }

    @Throws(Exception::class)
    suspend fun clearProfileLedger() = withContext(Dispatchers.Default + NonCancellable) { scope.clear() }

    @Throws(Exception::class)
    suspend fun reopenClearedProfile() = withContext(Dispatchers.Default + NonCancellable) { scope.reopen() }

    /** The Shortcuts "Add bank SMS" action. Can run before the app has ever opened, so it seeds first. */
    @Throws(Exception::class)
    fun importBankSms(sender: String?, body: String, receivedAtEpochMillis: Long): BankSmsImportResult =
        runBlocking {
            graph.initialize()
            importBankSmsUseCase.execute(sender, body, receivedAtEpochMillis)
        }

    @Throws(Exception::class)
    suspend fun importBankSmsWithAccountPreferences(
        sender: String?, body: String, receivedAtEpochMillis: Long, ignoredAccounts: List<IgnoredSmsAccount>
    ): BankSmsImportResult = withContext(Dispatchers.Default) {
        graph.initialize()
        importBankSmsUseCase.execute(sender, body, receivedAtEpochMillis, ignoredAccounts)
    }

    @Throws(Exception::class)
    suspend fun confirmTaughtBankSms(
        catalog: String,
        sender: String?,
        body: String,
        receivedAtEpochMillis: Long,
        ignoredAccounts: List<IgnoredSmsAccount>
    ): BankSmsImportResult = withContext(Dispatchers.Default) {
        graph.initialize()
        importBankSmsUseCase.confirmTaught(catalog, sender, body, receivedAtEpochMillis, ignoredAccounts)
    }

    /** Saves the on-device model's reading of an SMS [importBankSms] couldn't parse, if it validates. */
    @Throws(Exception::class)
    fun importAiReadSms(body: String, receivedAtEpochMillis: Long, reading: AiSmsReading, knownBank: String?): BankSmsImportResult =
        runBlocking {
            graph.initialize()
            importBankSmsUseCase.executeAiReading(body, receivedAtEpochMillis, reading, knownBank)
        }

    @Throws(Exception::class)
    suspend fun importAiReadSmsWithAccountPreferences(
        body: String, receivedAtEpochMillis: Long, reading: AiSmsReading, knownBank: String?, ignoredAccounts: List<IgnoredSmsAccount>
    ): BankSmsImportResult = withContext(Dispatchers.Default) {
        graph.initialize()
        importBankSmsUseCase.executeAiReading(body, receivedAtEpochMillis, reading, knownBank, ignoredAccounts)
    }

    // ── Bank texts no parser could read ──────────────────────

    /**
     * Holds a bank text the Shortcut couldn't save for the user to review. False when the same
     * text is already waiting. Throws when it couldn't be stored, so a caller holding it
     * elsewhere keeps it. The sender is optional in Shortcuts; none is stored as "".
     */
    @Throws(Exception::class)
    fun holdUnrecognizedSms(sender: String?, body: String, receivedAtEpochMillis: Long): Boolean = runBlocking {
        graph.database.unrecognizedSmsDao().insertIfNew(
            SharedUnrecognizedSmsEntity(
                sender = sender?.trim().orEmpty(),
                smsBody = body,
                receivedAtEpochMillis = receivedAtEpochMillis,
                createdAtEpochMillis = currentTimeMillis()
            )
        )
    }

    /** Newest first, each read again to start its Add. Empty if the read failed. */
    fun getUnrecognizedSms(): List<SharedUnrecognizedSmsItem> = try {
        runBlocking { graph.database.unrecognizedSmsDao().getVisible() }.map { row ->
            val reading = readUnrecognizedSms(row.sender.takeIf { it.isNotEmpty() }, row.smsBody, row.receivedAtEpochMillis)
            SharedUnrecognizedSmsItem(
                id = row.id,
                sender = row.sender,
                body = row.smsBody,
                receivedAtEpochMillis = row.receivedAtEpochMillis,
                bankName = reading.bankName?.takeIf { it.isNotBlank() },
                amountMinor = reading.amountMinor,
                currency = reading.currency,
                transactionType = reading.transactionType,
                merchantName = reading.merchantName,
                category = reading.merchantName?.let { merchant ->
                    SharedCategoryMapping.determineCategory(merchant, reading.transactionType ?: "EXPENSE")
                },
                accountLast4 = reading.accountLast4
            )
        }
    } catch (_: Throwable) {
        emptyList()
    }

    fun countUnrecognizedSms(): Int = try {
        runBlocking { graph.database.unrecognizedSmsDao().countVisible() }
    } catch (_: Throwable) {
        0
    }

    /** Dismisses one waiting text for good. Dismissing it twice is harmless. */
    fun deleteUnrecognizedSms(id: Long): Boolean = try {
        runBlocking { graph.database.unrecognizedSmsDao().delete(id) }
        true
    } catch (_: Throwable) {
        false
    }

    fun deleteAllUnrecognizedSms(): Boolean = try {
        runBlocking { graph.database.unrecognizedSmsDao().deleteAll() }
        true
    } catch (_: Throwable) {
        false
    }

    /**
     * The manual add, from waiting text [unrecognizedSmsId]: the row is saved and the text
     * removed in one write. If the text was already added or dismissed, nothing is saved and
     * lastError says so, so a second tap can't add it twice.
     */
    fun addTransactionFromUnrecognizedSms(
        unrecognizedSmsId: Long,
        merchantName: String,
        category: String,
        amountMinor: Long,
        note: String? = null,
        currency: String,
        transactionType: String,
        occurredAtEpochMillis: Long,
        bankName: String? = null,
        accountLast4: String? = null
    ): SharedHomeSnapshot = safeSnapshot {
        runBlocking {
            val input = ManualTransactionInput(
                amountMinor = amountMinor,
                merchantName = merchantName,
                category = category,
                note = note,
                currency = currency,
                transactionType = parseType(transactionType),
                occurredAtEpochMillis = occurredAtEpochMillis,
                bankName = bankName,
                accountLast4 = accountLast4
            )
            val body = graph.database.unrecognizedSmsDao().bodyOf(unrecognizedSmsId)
            when (val result = createUseCase.execute(input, resolvesUnrecognizedSmsId = unrecognizedSmsId, smsBody = body)) {
                is TransactionMutationResult.Success -> loadHomeSnapshot()
                is TransactionMutationResult.ValidationError -> loadHomeSnapshot(result.message)
                is TransactionMutationResult.NotFound -> loadHomeSnapshot(result.message)
            }
        }
    }

    // The iOS chat (Foundation Models). Lookups answer directly; adds, updates and deletes
    // only return a PendingChatAction, and nothing is written until chatConfirm.
    private val chatAssistant by lazy {
        ChatAssistant(graph.transactionRepository, graph.accountRepository, graph.categoryRepository)
    }

    // [month] is the caller's "this month" (iOS: the device calendar), the same one Home shows.
    @Throws(Exception::class)
    fun chatSystemPrompt(month: SpendingPeriod): String = runBlocking { graph.initialize(); chatAssistant.systemPrompt(month) }

    @Throws(Exception::class)
    fun chatMonthSummary(month: SpendingPeriod): String = runBlocking { chatAssistant.monthSummary(month) }

    @Throws(Exception::class)
    fun chatSpendingByCategory(category: String, month: SpendingPeriod): String =
        runBlocking { chatAssistant.spendingByCategory(category, month) }

    @Throws(Exception::class)
    fun chatProposeAdd(
        amount: Double,
        merchant: String,
        category: String,
        type: String,
        account: String,
        userMessage: String,
        currency: String
    ): ChatToolResult = runBlocking { chatAssistant.proposeAdd(amount, merchant, category, type, account, userMessage, currency) }

    @Throws(Exception::class)
    fun chatProposeChange(
        delete: Boolean,
        words: String,
        amount: Double,
        daysAgo: Int,
        newCategory: String,
        newMerchant: String
    ): ChatToolResult = runBlocking { chatAssistant.proposeChange(delete, words, amount, daysAgo, newCategory, newMerchant) }

    /** The user tapped the card's confirm button. Null when applied, else why it wasn't. */
    @Throws(Exception::class)
    fun chatConfirm(action: PendingChatAction): String? = runBlocking { chatAssistant.confirm(action) }

    fun initializeAndLoadHome(): SharedHomeSnapshot = safeSnapshot {
        runBlocking {
            graph.initialize()
            loadHomeSnapshot()
        }
    }

    fun addExpenseAndLoadHome(
        merchantName: String,
        category: String,
        amountMinor: Long,
        note: String? = null,
        currency: String = "INR"
    ): SharedHomeSnapshot = safeSnapshot {
        addTransactionAndLoadHome(
            merchantName = merchantName,
            category = category,
            amountMinor = amountMinor,
            note = note,
            currency = currency,
            transactionType = "EXPENSE",
            occurredAtEpochMillis = com.pennywiseai.shared.data.util.currentTimeMillis(),
            bankName = null,
            accountLast4 = null
        )
    }

    fun addTransactionAndLoadHome(
        merchantName: String,
        category: String,
        amountMinor: Long,
        note: String? = null,
        currency: String = "INR",
        transactionType: String = "EXPENSE",
        occurredAtEpochMillis: Long,
        bankName: String? = null,
        accountLast4: String? = null
    ): SharedHomeSnapshot = safeSnapshot {
        runBlocking {
            when (
                val result = createUseCase.execute(
                    ManualTransactionInput(
                        amountMinor = amountMinor,
                        merchantName = merchantName,
                        category = category,
                        note = note,
                        currency = currency,
                        transactionType = parseType(transactionType),
                        occurredAtEpochMillis = occurredAtEpochMillis,
                        bankName = bankName,
                        accountLast4 = accountLast4
                    )
                )
            ) {
                is TransactionMutationResult.Success -> loadHomeSnapshot()
                is TransactionMutationResult.ValidationError -> loadHomeSnapshot(result.message)
                is TransactionMutationResult.NotFound -> loadHomeSnapshot(result.message)
            }
        }
    }

    fun updateTransactionAndLoadHome(
        transactionId: Long,
        merchantName: String,
        category: String,
        amountMinor: Long,
        note: String? = null,
        currency: String = "INR",
        transactionType: String = "EXPENSE",
        occurredAtEpochMillis: Long,
        bankName: String? = null,
        accountLast4: String? = null
    ): SharedHomeSnapshot = safeSnapshot {
        runBlocking {
            when (
                val result = updateUseCase.execute(
                    transactionId = transactionId,
                    input = ManualTransactionInput(
                        amountMinor = amountMinor,
                        merchantName = merchantName,
                        category = category,
                        note = note,
                        currency = currency,
                        transactionType = parseType(transactionType),
                        occurredAtEpochMillis = occurredAtEpochMillis,
                        bankName = bankName,
                        accountLast4 = accountLast4
                    )
                )
            ) {
                is TransactionMutationResult.Success -> loadHomeSnapshot()
                is TransactionMutationResult.ValidationError -> loadHomeSnapshot(result.message)
                is TransactionMutationResult.NotFound -> loadHomeSnapshot(result.message)
            }
        }
    }

    @Throws(Exception::class)
    suspend fun previewStatementText(statementText: String): SharedStatementPreview =
        withContext(Dispatchers.Default) { importStatementUseCase.previewText(statementText) }

    @Throws(Exception::class)
    suspend fun previewStatementRows(rows: List<SharedParsedStatementTransaction>, invalidRows: Int): SharedStatementPreview =
        withContext(Dispatchers.Default) { importStatementUseCase.previewRows(rows, invalidRows) }

    @Throws(Exception::class)
    suspend fun commitStatement(preview: SharedStatementPreview, selectedIndices: List<Int>): SharedStatementImportResult =
        withContext(Dispatchers.Default) { importStatementUseCase.commit(preview, selectedIndices) }

    @Throws(Exception::class)
    suspend fun statementBalanceChecks(preview: SharedStatementPreview): List<SharedStatementBalanceCheck> =
        withContext(Dispatchers.Default) {
            val database = graph.database
            // The nested Room balance-check methods acquire a writer connection.
            database.withWriteTransaction {
                val rules = database.ruleDao().getActive()
                preview.rows.asSequence().map { it.candidate }
                    .filter { it.transaction.balanceAfterMinor != null && it.transaction.bankName != null && !it.isBlockedBy(rules) }
                    .groupBy { Triple(it.transaction.bankName, it.transaction.accountLast4.orEmpty(), it.transaction.currency) }
                    .values.mapNotNull { rows ->
                        val latest = rows.maxOf { it.transaction.occurredAtEpochMillis }
                        val possibleClosing = rows.filter { it.transaction.occurredAtEpochMillis == latest }
                            .distinctBy { it.transaction.balanceAfterMinor }
                        // Several figures at the same date/time cannot identify a closing balance.
                        possibleClosing.singleOrNull()?.let { database.ledgerDao().checkStatementBalance(it.transaction, it.ruleSubject) }
                    }
            }
        }

    @Throws(Exception::class)
    suspend fun applyStatementBalance(check: SharedStatementBalanceCheck): Boolean =
        withContext(Dispatchers.Default) { graph.database.ledgerDao().applyStatementBalance(check, currentTimeMillis()) }

    fun getAllTransactions(): List<SharedRecentTransactionItem> {
        return try {
            runBlocking {
                graph.transactionRepository.observeTransactions().first().map { it.toItem() }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun getTransactionById(transactionId: Long): SharedRecentTransactionItem? {
        return try {
            runBlocking {
                graph.transactionRepository.getById(transactionId)?.takeUnless { it.isDeleted }?.toItem()
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * How the row counts: [isRefund] (kept only on an INCOME row) lowers spending instead of
     * counting as income; [excludedFromAnalytics] leaves it out of every figure. Neither
     * moves a balance. False when the row is gone or the write failed.
     */
    fun setTransactionCounting(transactionId: Long, isRefund: Boolean, excludedFromAnalytics: Boolean): Boolean {
        return try {
            runBlocking {
                graph.transactionRepository.setCounting(transactionId, isRefund, excludedFromAnalytics, currentTimeMillis())
            }
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Splits the row's amount across categories, replacing any split it had; an empty list
     * removes the split. The parts are in the row's currency and must add up to its amount
     * exactly ([TransactionSplits]). Null when saved, else why nothing was saved.
     */
    fun replaceTransactionSplits(transactionId: Long, splits: List<SharedTransactionSplit>): String? {
        return try {
            runBlocking { graph.transactionRepository.replaceSplits(transactionId, splits) }
            null
        } catch (e: InvalidSplitException) {
            e.message
        } catch (e: TransactionGoneException) {
            e.message
        } catch (t: Throwable) {
            "Couldn't save the split: ${t.message ?: "Unknown error"}"
        }
    }

    // ── Tags ─────────────────────────────────────────────────
    // Labels across categories. They don't change how a row counts or any balance.

    /** Every tag a live transaction carries, by name. A tag nothing carries any more is gone. */
    fun getTags(): List<SharedTagItem> = try {
        runBlocking { graph.database.tagDao().tagsInUse().map { SharedTagItem(it.id, it.name, it.transactionCount) } }
    } catch (_: Throwable) {
        emptyList()
    }

    @Throws(Exception::class)
    suspend fun listMerchantAliases(): List<SharedMerchantAliasEntity> = withContext(Dispatchers.Default) {
        graph.database.merchantAliasDao().list()
    }

    /** Changes the presentation name only. A blank alias removes the override. */
    @Throws(Exception::class)
    suspend fun setMerchantDisplayAlias(merchantName: String, alias: String?) = withContext(Dispatchers.Default) {
        val name = merchantName.trim()
        val key = MerchantAliasNames.key(name)
        require(key.isNotEmpty()) { "Choose a merchant name." }
        val dao = graph.database.merchantAliasDao()
        if (alias.isNullOrBlank()) {
            dao.delete(key)
        } else {
            val text = requireNotNull(MerchantAliasNames.validatedAlias(alias)) { "The display name is too long." }
            dao.upsert(SharedMerchantAliasEntity(key, name, text, currentTimeMillis()))
        }
    }

    @Throws(Exception::class)
    suspend fun prepareRelayMerchantAliases(changes: List<SharedRelayMerchantAliasChange>): SharedRelayMerchantAliasDraft =
        withContext(Dispatchers.Default) {
            val inputs = validateRelayMerchantAliasChanges(changes)
            val selection = SharedDataGraph.currentSelection()
            check(selection.profileId == profileId && scope.available && SharedDataGraph.isCurrent(scope))
            val database = graph.database
            val entries = database.withReadTransaction {
                val dao = database.merchantAliasDao()
                val saved = dao.byKeys(inputs.map { it.key }).associateBy { it.merchantKey }
                val known = if (inputs.any { it.key !in saved }) {
                    dao.liveMerchantNames().groupBy { MerchantAliasNames.key(it) }
                } else emptyMap()
                inputs.map { input ->
                    val existing = saved[input.key]
                    val candidates = known[input.key].orEmpty()
                    val displayName = existing?.merchantName
                        ?: candidates.firstOrNull { it.trim() == input.merchant }?.trim()
                        ?: candidates.firstOrNull()?.trim()
                        ?: throw IllegalArgumentException("Choose a merchant already recorded in this ledger.")
                    SharedRelayMerchantAliasEntry(
                        input.key, SharedRelayMerchantAliasReviewItem(displayName, existing?.alias, input.alias), existing
                    )
                }
            }
            currentCoroutineContext().ensureActive()
            check(scope.available && SharedDataGraph.isCurrent(scope) && SharedDataGraph.currentSelection() === selection)
            SharedRelayMerchantAliasDraft(entries, scope, selection)
        }

    @Throws(Exception::class)
    suspend fun applyRelayMerchantAliases(
        draft: SharedRelayMerchantAliasDraft,
        isAuthorized: () -> Boolean
    ): SharedRelayMerchantAliasWriteResult = withContext(Dispatchers.Default) {
        fun canCommit() = draft.scope === scope && scope.available && SharedDataGraph.isCurrent(scope) &&
            SharedDataGraph.currentSelection() === draft.selection && isAuthorized()
        if (!canCommit()) return@withContext SharedRelayMerchantAliasWriteResult.STALE
        val database = graph.database
        try {
            database.withWriteTransaction {
                currentCoroutineContext().ensureActive()
                if (!canCommit()) return@withWriteTransaction SharedRelayMerchantAliasWriteResult.STALE
                val dao = database.merchantAliasDao()
                val current = dao.byKeys(draft.entries.map { it.key }).associateBy { it.merchantKey }
                if (draft.entries.any { current[it.key] != it.previous }) {
                    return@withWriteTransaction SharedRelayMerchantAliasWriteResult.STALE
                }
                val newKeys = draft.entries.filter { it.previous == null }.mapTo(mutableSetOf()) { it.key }
                if (newKeys.isNotEmpty() && !dao.liveMerchantNames().mapTo(mutableSetOf(), MerchantAliasNames::key).containsAll(newKeys)) {
                    return@withWriteTransaction SharedRelayMerchantAliasWriteResult.STALE
                }
                val changed = draft.entries.filter { it.review.alias != it.previous?.alias }
                val now = currentTimeMillis()
                for (entry in changed) {
                    currentCoroutineContext().ensureActive()
                    if (!canCommit()) throw RelayMerchantAliasAuthorizationExpired()
                    val alias = entry.review.alias
                    if (alias == null) {
                        dao.delete(entry.key)
                    } else {
                        dao.upsert(SharedMerchantAliasEntity(entry.key, entry.review.merchant, alias, now))
                    }
                }
                currentCoroutineContext().ensureActive()
                if (!canCommit()) throw RelayMerchantAliasAuthorizationExpired()
                if (changed.isEmpty()) SharedRelayMerchantAliasWriteResult.UNCHANGED else SharedRelayMerchantAliasWriteResult.APPLIED
            }
        } catch (_: RelayMerchantAliasAuthorizationExpired) {
            SharedRelayMerchantAliasWriteResult.STALE
        }
    }

    /**
     * The names of the tags the row carries, by name. Null when they couldn't be read, so an
     * editor doesn't take a failed read for "no tags" and save over the real ones.
     */
    fun getTransactionTags(transactionId: Long): List<String>? = try {
        runBlocking { graph.database.tagDao().tagsOf(transactionId).map { it.name } }
    } catch (_: Throwable) {
        null
    }

    /** The live rows carrying the tag [tagId]. */
    fun getTransactionIdsWithTag(tagId: Long): List<Long> = try {
        runBlocking { graph.database.tagDao().transactionIdsWith(tagId) }
    } catch (_: Throwable) {
        emptyList()
    }

    /**
     * Makes [names] the row's tags, in one write: a new name makes a tag, one differing only in
     * case or spacing reuses it, and a tag left out is removed from the row. Saving the same set
     * again changes nothing. Null when saved, else why nothing was saved.
     */
    fun setTransactionTags(transactionId: Long, names: List<String>): String? {
        return try {
            runBlocking { graph.database.tagDao().setTags(transactionId, names, currentTimeMillis()) }
            null
        } catch (e: TransactionGoneException) {
            e.message
        } catch (t: Throwable) {
            "Couldn't save the tags: ${t.message ?: "Unknown error"}"
        }
    }

    /** The transfer [transactionId] is one leg of; null for any other row, or when its pair isn't whole. */
    fun getTransfer(transactionId: Long): SharedTransferItem? {
        return try {
            runBlocking {
                val pairId = graph.transactionRepository.getById(transactionId)?.takeUnless { it.isDeleted }?.transferPairId
                    ?: return@runBlocking null
                val legs = graph.transactionRepository.getTransferLegs(pairId)
                // A restore between the two reads brings back the pair id on rows with new ids.
                if (legs.none { it.id == transactionId }) return@runBlocking null
                val from = legs.singleOrNull { !it.isTransferIn } ?: return@runBlocking null
                val to = legs.singleOrNull { it.isTransferIn } ?: return@runBlocking null
                SharedTransferItem(
                    amountMinor = from.amountMinor,
                    currency = from.currency,
                    occurredAtEpochMillis = from.occurredAtEpochMillis,
                    note = from.note,
                    fromBankName = from.bankName.orEmpty(),
                    fromAccountLast4 = from.accountLast4.orEmpty(),
                    toBankName = to.bankName.orEmpty(),
                    toAccountLast4 = to.accountLast4.orEmpty()
                )
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Moves [amountMinor] from one of the user's accounts to another: two linked rows, each moving
     * only its own account, saved together or not at all. Both accounts must be in [currency].
     * [pairId] is made once per form, so a repeated save adds nothing. Null when saved, else why not.
     */
    fun addTransfer(
        pairId: String,
        amountMinor: Long,
        currency: String,
        occurredAtEpochMillis: Long,
        note: String?,
        fromBankName: String,
        fromAccountLast4: String,
        toBankName: String,
        toAccountLast4: String
    ): String? = transferResult {
        transferUseCase.add(
            pairId,
            TransferInput(
                amountMinor, currency, occurredAtEpochMillis, note,
                TransferAccount(fromBankName, fromAccountLast4), TransferAccount(toBankName, toAccountLast4)
            )
        )
    }

    /** Rewrites both rows of the transfer [transactionId] is one side of. Null when saved, else why not. */
    fun updateTransfer(
        transactionId: Long,
        amountMinor: Long,
        currency: String,
        occurredAtEpochMillis: Long,
        note: String?,
        fromBankName: String,
        fromAccountLast4: String,
        toBankName: String,
        toAccountLast4: String
    ): String? = transferResult {
        transferUseCase.update(
            transactionId,
            TransferInput(
                amountMinor, currency, occurredAtEpochMillis, note,
                TransferAccount(fromBankName, fromAccountLast4), TransferAccount(toBankName, toAccountLast4)
            )
        )
    }

    private fun transferResult(write: suspend () -> TransactionMutationResult): String? = try {
        when (val result = runBlocking { write() }) {
            is TransactionMutationResult.Success -> null
            is TransactionMutationResult.ValidationError -> result.message
            is TransactionMutationResult.NotFound -> result.message
        }
    } catch (t: Throwable) {
        "Couldn't save the transfer: ${t.message ?: "Unknown error"}"
    }

    /** Deleting either side of a transfer deletes both. */
    fun deleteTransaction(transactionId: Long): Boolean {
        return try {
            runBlocking {
                graph.transactionRepository.softDelete(
                    transactionId,
                    com.pennywiseai.shared.data.util.currentTimeMillis()
                )
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    @Throws(Exception::class)
    suspend fun bulkEditTransactions(
        transactionIds: List<Long>,
        action: SharedBulkTransactionAction,
        category: String?
    ): SharedBulkTransactionResult = withContext(Dispatchers.Default) {
        graph.database.ledgerDao().bulkEdit(transactionIds, action, category, currentTimeMillis())
    }

    @Throws(Exception::class)
    suspend fun missingReceiptTransactions(transactionIds: List<Long>): List<Long> =
        withContext(Dispatchers.Default) { graph.database.ledgerDao().missingReceiptTransactions(transactionIds) }

    fun getAllCategories(): List<SharedCategoryItem> {
        return try {
            runBlocking {
                graph.categoryRepository.observeCategories().first().map { it.toCategoryItem() }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun createCategory(name: String, colorHex: String, isIncome: Boolean): Boolean =
        createCategoryWithParent(name, colorHex, isIncome, null)

    fun createCategoryWithParent(name: String, colorHex: String, isIncome: Boolean, parentId: Long?): Boolean {
        return try {
            runBlocking {
                val now = currentTimeMillis()
                val id = graph.categoryRepository.insertCategory(
                    com.pennywiseai.shared.data.model.SharedCategory(
                        name = name,
                        colorHex = colorHex,
                        isSystem = false,
                        isIncome = isIncome,
                        displayOrder = 999,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                        parentId = parentId
                    )
                )
                id > 0
            }
        } catch (_: Throwable) {
            false
        }
    }

    @Throws(Exception::class)
    suspend fun prepareRelayCategoryCreation(name: String, isIncome: Boolean): SharedRelayCategoryDraft =
        withContext(Dispatchers.Default) {
            val trimmed = name.trim()
            require(trimmed.isNotEmpty() && trimmed.length <= 100 && trimmed.none { it.isISOControl() })
            val selection = SharedDataGraph.currentSelection()
            check(selection.profileId == profileId && scope.available && SharedDataGraph.isCurrent(scope))
            val matches = graph.database.categoryDao().listCategories().filter { it.name.equals(trimmed, ignoreCase = true) }
            check(matches.size <= 1)
            val existing = matches.singleOrNull()
            check(existing == null || existing.isIncome == isIncome)
            check(scope.available && SharedDataGraph.currentSelection() === selection)
            SharedRelayCategoryDraft(existing?.name ?: trimmed, isIncome, scope, selection, existing)
        }

    @Throws(Exception::class)
    suspend fun commitRelayCategoryCreation(
        draft: SharedRelayCategoryDraft,
        isAuthorized: () -> Boolean
    ): SharedRelayCategoryWriteResult = withContext(Dispatchers.Default) {
        fun canCommit() = draft.scope === scope && scope.available && SharedDataGraph.isCurrent(scope) &&
            SharedDataGraph.currentSelection() === draft.selection && isAuthorized()
        if (!canCommit()) return@withContext SharedRelayCategoryWriteResult.STALE
        val now = currentTimeMillis()
        try {
            graph.database.categoryDao().commitRelayCreation(
                category = SharedCategoryEntity(
                    name = draft.name,
                    colorHex = "#78909C",
                    isIncome = draft.isIncome,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now
                ),
                expected = draft.existing,
                isAuthorized = ::canCommit
            )
        } catch (_: RelayCategoryAuthorizationExpired) {
            SharedRelayCategoryWriteResult.STALE
        }
    }

    fun updateCategory(id: Long, name: String, colorHex: String, isIncome: Boolean): Boolean =
        updateCategoryFields(id, name, colorHex, isIncome, null, replaceParent = false)

    fun updateCategoryWithParent(id: Long, name: String, colorHex: String, isIncome: Boolean, parentId: Long?): Boolean =
        updateCategoryFields(id, name, colorHex, isIncome, parentId, replaceParent = true)

    private fun updateCategoryFields(
        id: Long, name: String, colorHex: String, isIncome: Boolean, parentId: Long?, replaceParent: Boolean
    ): Boolean {
        return try {
            runBlocking {
                val database = graph.database
                database.withWriteTransaction {
                    val categoryDao = database.categoryDao()
                    val existing = categoryDao.getById(id) ?: return@withWriteTransaction false
                    val updated = categoryDao.updateCustom(
                        existing.copy(
                            name = name,
                            colorHex = colorHex,
                            isIncome = isIncome,
                            updatedAtEpochMillis = currentTimeMillis(),
                            parentId = if (replaceParent) parentId else existing.parentId
                        )
                    )
                    if (updated && existing.name != name) {
                        val ruleDao = database.ruleDao()
                        for (rule in ruleDao.listForReview()) {
                            val renamed = rule.withCategoryReferencesRenamed(existing.name, name)
                            if (renamed != rule) ruleDao.upsert(renamed)
                        }
                    }
                    updated
                }
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun deleteCategory(id: Long): Boolean {
        return try {
            runBlocking {
                graph.categoryRepository.deleteCategory(id)
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun reorderCustomCategories(ids: List<Long>): Boolean = try {
        runBlocking { graph.database.categoryDao().reorderCustomCategories(ids) }
    } catch (_: Exception) {
        false
    }

    // ── Budget methods ──────────────────────────────────────────

    fun getAllBudgets(): List<SharedBudgetItem> = try {
        runBlocking {
            val now = currentTimeMillis()
            val zone = TimeZone.currentSystemDefault()
            val budgets = graph.budgetRepository.observeBudgets().first()
            val transactions = graph.transactionRepository.observeTransactions().first().map { it.toItem() }
            val parents = CategoryHierarchy.parents(graph.categoryRepository.observeCategories().first().map { it.toCategoryItem() })
            budgets.map { budget ->
                val categories = graph.budgetRepository.observeBudgetCategories(budget.id).first()
                budgetItem(budget, categories, transactions, parents, BudgetCycles.resolve(budget, now, zone), zone)
            }
        }
    } catch (_: Exception) {
        emptyList()
    }

    /** Read one bounded range with the labels used to filter it, from one pinned profile. */
    @Throws(Exception::class)
    suspend fun captureRelayLedger(
        from: Long,
        through: Long,
        requestedTags: List<String>
    ): SharedRelayLedger = withContext(Dispatchers.Default) {
        check(isCurrentProfileScope && profileId == SharedDataGraph.activeProfileId())
        val database = graph.database
        val snapshot = database.withReadTransaction {
            val tags = database.tagDao()
            val tagKeys = requestedTags.mapNotNullTo(mutableSetOf(), Tags::key)
            val matches = if (tagKeys.isEmpty()) emptyList() else tags.tagsInUse()
                .filter { Tags.key(it.name) in tagKeys }
                .map { tag -> SharedRelayTagMatches(tag.name, tags.transactionIdsWith(tag.id)) }
            SharedRelayLedger(
                transactions = database.transactionDao().liveTransactionsInRange(from, through)
                    .map { it.toDomain().toItem().copy(note = null) },
                categories = database.categoryDao().listCategories().map { it.toDomain().toCategoryItem() },
                aliases = database.merchantAliasDao().list(),
                tags = matches
            )
        }
        check(isCurrentProfileScope && profileId == SharedDataGraph.activeProfileId())
        snapshot
    }

    /** Relay reads only user-authored rules from the selected ledger. */
    @Throws(Exception::class)
    suspend fun listRelayRules(): List<SharedRuleItem> = withContext(Dispatchers.Default) {
        check(isCurrentProfileScope && profileId == SharedDataGraph.activeProfileId())
        val rules = graph.ruleRepository.observeRules().first().filterNot { it.isSystemTemplate }
        check(isCurrentProfileScope && profileId == SharedDataGraph.activeProfileId())
        rules.map { it.toRuleItem() }
    }

    /** Read a bounded window and its insight inputs atomically from the active ledger. */
    @Throws(Exception::class)
    suspend fun captureSpendingInsightLedger(from: Long, through: Long): SharedSpendingInsightLedger =
        withContext(Dispatchers.Default) {
            check(isCurrentProfileScope && profileId == SharedDataGraph.activeProfileId())
            val database = graph.database
            val snapshot = database.withReadTransaction {
                SharedSpendingInsightLedger(
                    transactions = database.transactionDao().liveTransactionsInRange(from, through)
                        .map { it.toDomain().toItem().copy(note = null) },
                    categories = database.categoryDao().listCategories().map { it.toDomain().toCategoryItem() },
                    trackedPayments = database.subscriptionDao().list().filter { it.isExpense }.map { it.toSubscriptionItem() }
                )
            }
            check(isCurrentProfileScope && profileId == SharedDataGraph.activeProfileId())
            snapshot
        }

    /** Read the balances and schedules from this ledger together so a posting counts at most once. */
    @Throws(Exception::class)
    suspend fun readPaydayProjection(): List<PaydayProjectionRow> = withContext(Dispatchers.Default) {
        check(isCurrentProfileScope && profileId == SharedDataGraph.activeProfileId())
        val database = graph.database
        val now = currentTimeMillis()
        val zone = TimeZone.currentSystemDefault()
        val projection = database.withReadTransaction {
            val cards = database.cardDao().listCreditCards()
            val paymentStart = PaydayLedger.paymentStart(cards, zone)?.takeIf { it <= now }
            val ledger = database.ledgerDao()
            val links = ledger.cardStatementPayments()
            val incoming = if (paymentStart == null) emptyList() else database.transactionDao().incomingCardPaymentCandidates(paymentStart, now)
            PaydayLedger.read(
                today = PaydayLedger.today(now, zone),
                zone = zone,
                accounts = database.accountBalanceDao().getDistinctAccounts(),
                subscriptions = database.subscriptionDao().list(),
                templates = database.recurringTemplateDao().list(),
                cards = cards,
                transactions = incoming + if (links.isEmpty()) emptyList() else ledger.cardStatementPaymentTransactions(),
                payments = links
            )
        }
        check(isCurrentProfileScope && profileId == SharedDataGraph.activeProfileId())
        projection
    }

    /** A coherent cash, bill and budget snapshot for the active Home ledger. */
    @Throws(Exception::class)
    suspend fun readSafeToSpend(excludedAccounts: List<SafeToSpendAccountIdentity>): SafeToSpendSnapshot =
        withContext(Dispatchers.Default) {
            check(isCurrentProfileScope && profileId == SharedDataGraph.activeProfileId())
            val database = graph.database
            val now = currentTimeMillis()
            val zone = TimeZone.currentSystemDefault()
            val today = PaydayLedger.today(now, zone)
            val end = SafeToSpend.calendarEnd(today)
            val result = database.withReadTransaction {
                val accounts = database.accountBalanceDao().getDistinctAccounts()
                val exclusions = excludedAccounts.toSet()
                val spendable = accounts.filter(SafeToSpend::isSpendable).map {
                    SafeToSpend.account(it, it.toAccountItem(), exclusions)
                }
                val cards = database.cardDao().listCreditCards()
                val ledger = database.ledgerDao()
                val paymentStart = CardStatementPayments.paymentStart(cards, zone)?.takeIf { it <= now }
                val incoming = if (paymentStart == null) emptyList() else {
                    database.transactionDao().incomingCardPaymentCandidates(paymentStart, now)
                }
                val links = ledger.cardStatementPayments()
                val explicitEvidence = if (links.isEmpty()) emptyList() else ledger.cardStatementPaymentTransactions()
                val statuses = CardStatementPayments.statuses(cards, accounts, incoming + explicitEvidence, links, today, zone)
                val (bills, gaps) = SafeToSpend.commitments(today, end, zone, database.subscriptionDao().list(), cards, statuses)
                val budgets = database.budgetDao().activeAllExpenseLimits().mapNotNull { budget ->
                    val period = BudgetCycles.resolve(budget, now, zone)
                    if (period.contains(now)) budget to period else null
                }
                val budgetItems = if (budgets.isEmpty()) emptyList() else {
                    val from = budgets.minOf { (budget, period) ->
                        if (budget.rolloverSinceEpochMillis != null && budget.repeatAnchor != null) {
                            BudgetCycles.resolve(budget, period.startEpochMillis - 1, zone).startEpochMillis
                        } else period.startEpochMillis
                    }
                    val through = budgets.maxOf { (_, period) -> period.endEpochMillis } - 1
                    val rows = database.transactionDao().liveTransactionsInRange(from, through).map { it.toDomain().toItem() }
                    val parents = CategoryHierarchy.parents(database.categoryDao().listCategories().map { it.toDomain().toCategoryItem() })
                    budgets.map { (budget, period) -> budgetItem(budget, emptyList(), rows, parents, period, zone) }
                }
                SafeToSpend.calculate(today, end, now, spendable, bills, budgetItems, gaps)
            }
            check(isCurrentProfileScope && profileId == SharedDataGraph.activeProfileId())
            result
        }

    /** Read the requested sections from this pinned ledger. A failed read must not clear a receiver's snapshots. */
    @Throws(Exception::class)
    suspend fun captureWebhookLedger(
        currency: String, from: Long, through: Long, capturedAt: Long,
        needsTransactions: Boolean, needsBudgets: Boolean, needsAccounts: Boolean, needsSubscriptions: Boolean
    ): SharedWebhookLedger = withContext(Dispatchers.Default) {
        check(isCurrentProfileScope)
        val ledgerRows = if (needsTransactions || needsBudgets) {
            graph.transactionRepository.observeTransactions().first().filter { it.currency == currency }
        } else emptyList()
        val budgets = if (needsBudgets) {
            val zone = TimeZone.currentSystemDefault()
            val transactions = ledgerRows.map { it.toItem() }
            val parents = CategoryHierarchy.parents(graph.categoryRepository.observeCategories().first().map { it.toCategoryItem() })
            graph.budgetRepository.observeBudgets().first().filter { it.currency == currency && it.isActive }.map { budget ->
                val categories = graph.budgetRepository.observeBudgetCategories(budget.id).first()
                budgetItem(budget, categories, transactions, parents, BudgetCycles.resolve(budget, capturedAt, zone), zone)
            }
        } else emptyList()
        val accounts = if (needsAccounts) {
            graph.accountRepository.getDistinctAccounts().filter { it.currency == currency }.map { it.toAccountItem() }
        } else emptyList()
        val subscriptions = if (needsSubscriptions) {
            graph.subscriptionRepository.observeAll().first()
                .filter { it.isExpense && it.currency == currency }.map { it.toSubscriptionItem() }
        } else emptyList()
        check(isCurrentProfileScope)
        SharedWebhookLedger(
            transactions = if (needsTransactions) {
                ledgerRows.filter { it.occurredAtEpochMillis in from..through }.map {
                    SharedWebhookTransaction(it.toItem(), it.updatedAtEpochMillis)
                }
            } else emptyList(),
            budgets = budgets,
            accounts = accounts,
            subscriptions = subscriptions,
            liveTransactionIds = if (needsTransactions) ledgerRows.map { it.id } else emptyList()
        )
    }

    fun getBudgetDetail(budgetId: Long): SharedBudgetItem? = getAllBudgets().firstOrNull { it.id == budgetId }

    /** Spend for a half-open window, using the same scope and rules as the budget and its history. */
    fun getBudgetSpending(budgetId: Long, period: SpendingPeriod): Long? = try {
        runBlocking {
            if (period.startEpochMillis >= period.endEpochMillis) return@runBlocking null
            val database = graph.database
            database.withReadTransaction {
                val budget = database.budgetDao().byId(budgetId) ?: return@withReadTransaction null
                val categories = database.budgetDao().categoriesForBudget(budgetId)
                val parents = CategoryHierarchy.parents(database.categoryDao().listCategories().map { it.toDomain().toCategoryItem() })
                val rows = database.transactionDao().liveTransactionsInRange(period.startEpochMillis, period.endEpochMillis - 1)
                    .map { it.toDomain().toItem() }
                BudgetSpending.calculate(budget.currency, categories, rows, parents, period).totalMinor
            }
        }
    } catch (_: Exception) {
        null
    }

    /** Earlier windows are calculated from the ledger and the budget's current settings. */
    fun getBudgetHistory(budgetId: Long): List<SharedBudgetItem> = try {
        runBlocking {
            val budget = graph.budgetRepository.observeBudgets().first().firstOrNull { it.id == budgetId }
                ?: return@runBlocking emptyList()
            if (budget.repeatAnchor == null) return@runBlocking emptyList()
            val zone = TimeZone.currentSystemDefault()
            val categories = graph.budgetRepository.observeBudgetCategories(budget.id).first()
            val transactions = graph.transactionRepository.observeTransactions().first().map { it.toItem() }
            val parents = CategoryHierarchy.parents(graph.categoryRepository.observeCategories().first().map { it.toCategoryItem() })
            val current = BudgetCycles.resolve(budget, currentTimeMillis(), zone)
            val past = BudgetCycles.resolve(budget, current.startEpochMillis - 1, zone)
            generateSequence(past) { window ->
                BudgetCycles.resolve(budget, window.startEpochMillis - 1, zone).takeIf { it.startEpochMillis < window.startEpochMillis }
            }.take(12).map { budgetItem(budget, categories, transactions, parents, it, zone) }.toList()
        }
    } catch (_: Exception) {
        emptyList()
    }

    private fun budgetItem(
        budget: SharedBudgetEntity,
        categories: List<SharedBudgetCategoryEntity>,
        transactions: List<SharedRecentTransactionItem>,
        parents: Map<String, String>,
        period: SpendingPeriod,
        zone: TimeZone
    ): SharedBudgetItem {
        val spending = BudgetSpending.calculate(budget.currency, categories, transactions, parents, period)
        val carry = budget.rolloverSinceEpochMillis?.takeIf {
            budget.groupType == "LIMIT" && budget.repeatAnchor != null
        }?.let { since ->
            val previous = BudgetCycles.resolve(budget, period.startEpochMillis - 1, zone)
            val previousSpend = if (previous.startEpochMillis < period.startEpochMillis && previous.endEpochMillis > since) {
                BudgetSpending.calculate(budget.currency, categories, transactions, parents, previous).totalMinor
            } else {
                null
            }
            BudgetCycles.rollover(budget.limitMinor, previousSpend)
        } ?: 0L
        return SharedBudgetItem(
            id = budget.id,
            name = budget.name,
            limitMinor = BudgetCycles.effectiveLimit(budget.limitMinor, carry),
            spentMinor = spending.totalMinor,
            periodType = budget.periodType,
            groupType = budget.groupType,
            currency = budget.currency,
            isActive = budget.isActive,
            categoryBreakdowns = categories.map {
                val key = BudgetBucketKey.of(it.categoryName, it.matchType)
                SharedBudgetCategoryBreakdown(
                    it.categoryName, it.budgetAmountMinor, spending.byBucket[key] ?: 0L, it.matchType.ifEmpty { null }
                )
            },
            startEpochMillis = period.startEpochMillis,
            endEpochMillis = period.endEpochMillis,
            baseLimitMinor = budget.limitMinor,
            rolloverMinor = carry,
            repeatAnchor = budget.repeatAnchor,
            rolloverEnabled = budget.rolloverSinceEpochMillis != null,
            weekendRegion = budget.weekendRegion
        )
    }

    fun createBudget(
        name: String,
        limitMinor: Long,
        periodType: String,
        startEpochMillis: Long,
        endEpochMillis: Long,
        groupType: String = "LIMIT",
        currency: String = "INR",
        categoryLimits: List<SharedBudgetCategoryBreakdown> = emptyList(),
        repeatAnchor: Int? = null,
        rolloverEnabled: Boolean = false,
        weekendRegion: String = ""
    ): Long = try {
        runBlocking {
            val now = currentTimeMillis()
            saveBudget(
                SharedBudgetEntity(
                    name = name.trim(),
                    limitMinor = limitMinor,
                    periodType = periodType,
                    startEpochMillis = startEpochMillis,
                    endEpochMillis = endEpochMillis,
                    groupType = groupType,
                    currency = currency,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                    repeatAnchor = repeatAnchor,
                    weekendRegion = weekendRegion
                ),
                categoryLimits,
                rolloverEnabled
            )
        }
    } catch (_: Exception) {
        -1L
    }

    fun updateBudget(
        id: Long,
        name: String,
        limitMinor: Long,
        periodType: String,
        startEpochMillis: Long,
        endEpochMillis: Long,
        groupType: String = "LIMIT",
        currency: String = "INR",
        categoryLimits: List<SharedBudgetCategoryBreakdown> = emptyList(),
        repeatAnchor: Int? = null,
        rolloverEnabled: Boolean = false,
        weekendRegion: String = ""
    ): Boolean = try {
        runBlocking {
            val now = currentTimeMillis()
            saveBudget(
                SharedBudgetEntity(
                    id = id,
                    name = name.trim(),
                    limitMinor = limitMinor,
                    periodType = periodType,
                    startEpochMillis = startEpochMillis,
                    endEpochMillis = endEpochMillis,
                    groupType = groupType,
                    currency = currency,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                    repeatAnchor = repeatAnchor,
                    weekendRegion = weekendRegion
                ),
                categoryLimits,
                rolloverEnabled
            ) > 0
        }
    } catch (_: Exception) {
        false
    }

    private suspend fun saveBudget(
        draft: SharedBudgetEntity,
        categoryLimits: List<SharedBudgetCategoryBreakdown>,
        rolloverEnabled: Boolean
    ): Long = graph.database.withWriteTransaction {
        require(draft.limitMinor >= 0 && draft.name.isNotBlank())
        require(draft.repeatAnchor == null || BudgetCycles.supportsAnchor(draft.periodType, draft.repeatAnchor))
        require(categoryLimits.all { it.matchType.isNullOrEmpty() || (it.matchType == BudgetSpending.INVESTMENT && it.categoryName.isNotBlank()) })
        val nextLimits = categoryLimits.associate { BudgetBucketKey.of(it.categoryName, it.matchType) to it.limitMinor }
        require(nextLimits.size == categoryLimits.size)
        val dao = graph.database.budgetDao()
        val before = if (draft.id != 0L) {
            dao.byId(draft.id) ?: return@withWriteTransaction -1L
        } else {
            null
        }
        val oldLimits = before?.takeIf { rolloverEnabled && draft.groupType == "LIMIT" && draft.repeatAnchor != null }
            ?.let { dao.categoriesForBudget(it.id) }.orEmpty()
        val rolloverSince = BudgetCycles.rolloverSince(
            before, draft, oldLimits.associate { BudgetBucketKey.of(it.categoryName, it.matchType) to it.budgetAmountMinor },
            nextLimits, rolloverEnabled
        )
        val budgetId = graph.budgetRepository.upsertBudget(
            draft.copy(
                createdAtEpochMillis = before?.createdAtEpochMillis ?: draft.createdAtEpochMillis,
                isActive = before?.isActive ?: draft.isActive,
                rolloverSinceEpochMillis = rolloverSince
            )
        )
        graph.budgetRepository.replaceBudgetCategories(
            budgetId = budgetId,
            categories = categoryLimits.map {
                SharedBudgetCategoryEntity(
                    budgetId = budgetId, categoryName = it.categoryName, budgetAmountMinor = it.limitMinor, matchType = it.matchType.orEmpty()
                )
            }
        )
        budgetId
    }

    fun deleteBudget(id: Long): Boolean {
        return try {
            runBlocking {
                graph.budgetRepository.deleteBudget(id)
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    // ── Account methods ────────────────────────────────────────

    fun getAllAccounts(): List<SharedAccountItem> {
        return try {
            runBlocking {
                graph.accountRepository.getDistinctAccounts().map { it.toAccountItem() }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    @Throws(Exception::class)
    suspend fun setLowBalanceAlert(bankName: String, accountLast4: String, currency: String, thresholdMinor: Long?) =
        withContext(Dispatchers.Default) {
            ImportBankSmsUseCase.withCaptureLock {
                graph.database.withWriteTransaction {
                    val dao = graph.database.accountBalanceDao()
                    val row = requireNotNull(dao.getLatest(bankName, accountLast4)) { "The account no longer exists." }
                    require(row.currency.equals(currency, true) && accountSupportsLowBalanceAlert(row.isCreditCard, row.accountType)) {
                        "The account changed. Reopen it and try again."
                    }
                    require(thresholdMinor == null || thresholdMinor >= 0) { "Enter a nonnegative balance." }
                    dao.setLowBalanceThreshold(row.bankName, row.accountLast4, row.currency, thresholdMinor)
                }
            }
        }

    /**
     * Add or edit an account; [balanceMinor] is what it holds now. An account opened here (not a
     * credit card, no SMS balance) then follows the transactions added to it.
     */
    fun createAccount(
        bankName: String,
        accountLast4: String,
        accountType: String = "SAVINGS",
        balanceMinor: Long = 0L,
        currency: String = "INR"
    ): Boolean {
        return try {
            runBlocking {
                ImportBankSmsUseCase.withCaptureLock {
                    val now = currentTimeMillis()
                    graph.database.ledgerDao().saveAccount(
                        com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity(
                            bankName = bankName.trim(),
                            accountLast4 = accountLast4.trim(),
                            timestampEpochMillis = now,
                            balanceMinor = balanceMinor,
                            accountType = accountType,
                            isCreditCard = accountType.equals("CREDIT", ignoreCase = true),
                            currency = currency,
                            createdAtEpochMillis = now
                        )
                    )
                }
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun renameAccount(oldBankName: String, newBankName: String, accountLast4: String): Boolean {
        return try {
            runBlocking {
                ImportBankSmsUseCase.withCaptureLock {
                    graph.database.ledgerDao().renameAccountKeepingCaptureAliases(oldBankName, newBankName, accountLast4)
                }
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    @Throws(Exception::class)
    suspend fun editAccount(
        oldBankName: String,
        newBankName: String,
        accountLast4: String,
        accountType: String,
        balanceMinor: Long,
        currency: String
    ) = withContext(Dispatchers.Default) {
        ImportBankSmsUseCase.withCaptureLock {
            val now = currentTimeMillis()
            graph.database.ledgerDao().editAccount(
                oldBankName,
                com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity(
                    bankName = newBankName.trim(),
                    accountLast4 = accountLast4,
                    timestampEpochMillis = now,
                    balanceMinor = balanceMinor,
                    accountType = accountType,
                    isCreditCard = accountType == "CREDIT",
                    currency = currency,
                    createdAtEpochMillis = now
                )
            )
        }
    }

    @Throws(Exception::class)
    suspend fun mergeAccounts(source: SharedAccountItem, target: SharedAccountItem) =
        mergeAccountsWithCaptureRouting(source, target, routeFutureMessages = false)

    fun canRouteCaptureAfterMerge(source: SharedAccountItem, target: SharedAccountItem): Boolean =
        !source.isCreditCard && !target.isCreditCard && source.currency.equals(target.currency, true) &&
            SharedAccountCaptureAliasEntity(
                SharedAccountCaptureAliasEntity.canonicalBank(source.bankName), source.accountLast4, source.currency.uppercase(),
                target.bankName, target.accountLast4
            ).isWellFormed()

    @Throws(Exception::class)
    suspend fun mergeAccountsWithCaptureRouting(source: SharedAccountItem, target: SharedAccountItem, routeFutureMessages: Boolean) =
        withContext(Dispatchers.Default) {
            ImportBankSmsUseCase.withCaptureLock {
                graph.database.ledgerDao().mergeAccounts(
                    source.bankName, source.accountLast4, target.bankName, target.accountLast4, routeFutureMessages
                )
            }
        }

    fun deleteAccount(bankName: String, accountLast4: String): Boolean {
        return try {
            runBlocking {
                ImportBankSmsUseCase.withCaptureLock { graph.database.ledgerDao().deleteManagedAccount(bankName, accountLast4) }
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun getAccountTransactions(bankName: String, accountLast4: String): List<SharedRecentTransactionItem> {
        return try {
            runBlocking {
                graph.transactionRepository.observeTransactions().first()
                    // A row added with no last four belongs to the account stored with "".
                    .filter { it.bankName == bankName && it.accountLast4.orEmpty() == accountLast4 }
                    .map { it.toItem() }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    @Throws(Exception::class)
    suspend fun accountBalanceHistory(
        bankName: String,
        accountLast4: String,
        beforeTime: Long,
        beforeId: Long
    ): List<SharedBalanceCheckpoint> =
        graph.database.accountBalanceDao().getHistory(bankName, accountLast4, beforeTime, beforeId, BALANCE_HISTORY_PAGE_SIZE)
            .map { SharedBalanceCheckpoint(it.id, it.balanceMinor, it.currency, it.timestampEpochMillis) }

    // ── Card methods ─────────────────────────────────────────

    fun getAllCards(): List<SharedCardItem> {
        return try {
            runBlocking {
                graph.accountRepository.observeCards().first().map { it.toCardItem() }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun createCard(
        cardLast4: String,
        cardType: String = "CREDIT",
        bankName: String,
        accountLast4: String? = null
    ): Boolean {
        return try {
            runBlocking {
                graph.database.ledgerDao().writeManagedCard(
                    null, cardLast4.trim(), cardType, bankName.trim(), accountLast4?.trim(), true, currentTimeMillis()
                )
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun deleteCard(cardId: Long): Boolean {
        return try {
            runBlocking {
                graph.accountRepository.deleteCardById(cardId)
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    @Throws(Exception::class)
    suspend fun saveManagedCard(
        id: Long?,
        cardLast4: String,
        cardType: String,
        bankName: String,
        link: String?,
        isActive: Boolean
    ) = withContext(Dispatchers.Default) {
        require(cardLast4.length == 4 && cardLast4.all { it in '0'..'9' } && bankName.isNotBlank())
        require(cardType in setOf("CREDIT", "DEBIT"))
        graph.database.ledgerDao().writeManagedCard(id, cardLast4, cardType, bankName.trim(), link, isActive, currentTimeMillis())
    }

    @Throws(Exception::class)
    suspend fun saveManagedCardWithCurrency(
        id: Long?, cardLast4: String, cardType: String, bankName: String, link: String?, isActive: Boolean, currency: String
    ) = withContext(Dispatchers.Default) {
        require(cardLast4.length == 4 && cardLast4.all { it in '0'..'9' } && bankName.isNotBlank())
        require(cardType in setOf("CREDIT", "DEBIT") && currency.length == 3 && currency.all { it in 'A'..'Z' })
        graph.database.ledgerDao().writeManagedCard(
            id, cardLast4, cardType, bankName.trim(), link, isActive, currentTimeMillis(), selectedCurrency = currency
        )
    }

    @Throws(Exception::class)
    suspend fun reviewCardCreditCorrection(
        bankName: String,
        cardLast4: String,
        transactionId: Long?,
        sender: String?,
        body: String
    ): CardCreditCorrectionReview = withContext(Dispatchers.Default) {
        requireCurrentCardLedger()
        val now = currentTimeMillis()
        val evidence = requireNotNull(parseCardCreditEvidence(bankName, cardLast4, transactionId, sender, body, now)) {
            "Use the original bank message for this card with an explicitly reported available credit amount."
        }
        val database = graph.database
        val plan = database.withReadTransaction {
            val row = database.transactionDao().getByHash(evidence.transactionHash)
            database.ledgerDao().planCardCreditCorrection(evidence, row, now)
        }
        requireCurrentCardLedger()
        CardCreditCorrectionReview(evidence, requireNotNull(plan) {
            "No matching saved transaction has a correctable balance or a newer available credit observation."
        })
    }

    @Throws(Exception::class)
    suspend fun saveCardCreditCorrection(review: CardCreditCorrectionReview) = withContext(Dispatchers.Default) {
        ImportBankSmsUseCase.withCaptureLock {
            requireCurrentCardLedger()
            val database = graph.database
            database.withWriteTransaction {
                requireCurrentCardLedger()
                val now = currentTimeMillis()
                val row = database.transactionDao().getByHash(review.evidence.transactionHash)
                val current = database.ledgerDao().planCardCreditCorrection(review.evidence, row, now)
                check(current == review.plan) { "The card or balance changed. Review the message again." }
                database.ledgerDao().applyCardCreditCorrection(review.plan, now)
                requireCurrentCardLedger()
            }
        }
    }

    @Throws(Exception::class)
    suspend fun saveCardStatement(
        bankName: String,
        cardLast4: String,
        expectedCurrency: String,
        settings: CardStatementSettings
    ) = withContext(Dispatchers.Default) {
        require(bankName.isNotBlank() && cardLast4.isNotBlank()) { "Choose a tracked credit card." }
        graph.database.ledgerDao().writeCardStatement(bankName, cardLast4, expectedCurrency, settings, currentTimeMillis())
    }

    @Throws(Exception::class)
    suspend fun readCardStatementStatus(bankName: String, cardLast4: String, currency: String): SharedCardStatementStatus? =
        withContext(Dispatchers.Default) {
            requireCurrentCardLedger()
            val database = graph.database
            val now = currentTimeMillis()
            val zone = TimeZone.currentSystemDefault()
            val result = database.withReadTransaction {
                val cards = database.cardDao().listCreditCards().filter {
                    it.bankName.equals(bankName, true) && it.cardLast4 == cardLast4 && it.currency.equals(currency, true)
                }
                val ledger = database.ledgerDao()
                val links = ledger.cardStatementPayments()
                val start = CardStatementPayments.paymentStart(cards, zone)?.takeIf { it <= now }
                val incoming = if (start == null) emptyList() else database.transactionDao().incomingCardPaymentCandidates(start, now)
                val evidence = if (links.isEmpty()) emptyList() else ledger.cardStatementPaymentTransactions()
                CardStatementPayments.statuses(
                    cards, database.accountBalanceDao().getDistinctAccounts(), incoming + evidence, links,
                    PaydayLedger.today(now, zone), zone, includeInactive = true
                ).singleOrNull {
                    it.bankName.equals(bankName, true) && it.cardLast4 == cardLast4 && it.currency.equals(currency, true)
                }
            }
            requireCurrentCardLedger()
            result
        }

    @Throws(Exception::class)
    suspend fun readCardStatementPaymentCandidates(
        cardId: Long, statementDateEpochMillis: Long, query: String
    ): List<SharedCardStatementPaymentCandidate> = withContext(Dispatchers.Default) {
        requireCurrentCardLedger()
        val database = graph.database
        val now = currentTimeMillis()
        val zone = TimeZone.currentSystemDefault()
        val candidates = database.withReadTransaction {
            val card = database.cardDao().getById(cardId)?.takeIf {
                it.isActive && it.cardType == "CREDIT" && it.statementDateEpochMillis == statementDateEpochMillis && (it.statementAmountMinor ?: 0L) > 0L
            } ?: return@withReadTransaction emptyList()
            val from = CardStatementPayments.firstPaymentAt(statementDateEpochMillis, zone)?.takeIf { it <= now }
                ?: return@withReadTransaction emptyList()
            val ledger = database.ledgerDao()
            val accounts = database.accountBalanceDao().getDistinctAccounts()
            val debits = ledger.cardStatementDebitCandidates(card.currency, from, now, query.trim().take(120)).asSequence()
                .filter { CardStatementPayments.isPayerDebit(it, card) && accounts.any { account -> CardStatementPayments.payerAccount(it, account) } }
                .take(50).toList()
            if (debits.isEmpty()) return@withReadTransaction emptyList()
            val unavailable = ledger.cardStatementPayments().flatMap { listOfNotNull(it.transactionId, it.counterpartTransactionId) }.toSet()
            val receipts = database.transactionDao().incomingCardPaymentCandidates(from, now).filter { receipt ->
                receipt.id !in unavailable && debits.any { CardStatementPayments.isPossibleCounterpart(it, receipt, card) } &&
                    ledger.splitCount(receipt.id) == 0 && ledger.movementAmounts(receipt.id).isEmpty()
            }
            debits.map { debit ->
                val matches = receipts.asSequence().filter { CardStatementPayments.isPossibleCounterpart(debit, it, card) }
                    .take(8).map(CardStatementPayments::transactionItem).toList()
                SharedCardStatementPaymentCandidate(CardStatementPayments.transactionItem(debit), matches)
            }
        }
        requireCurrentCardLedger()
        candidates
    }

    @Throws(Exception::class)
    suspend fun linkCardStatementPayment(
        cardId: Long, statementDateEpochMillis: Long, transactionId: Long, expectedAmountMinor: Long, counterpartTransactionId: Long?
    ) = withContext(Dispatchers.Default) {
        requireCurrentCardLedger()
        val database = graph.database
        database.withWriteTransaction {
            requireCurrentCardLedger()
            database.ledgerDao().linkCardStatementPayment(
                cardId, statementDateEpochMillis, transactionId, expectedAmountMinor, counterpartTransactionId,
                currentTimeMillis(), TimeZone.currentSystemDefault()
            )
            requireCurrentCardLedger()
        }
    }

    @Throws(Exception::class)
    suspend fun unlinkCardStatementPayment(cardId: Long, transactionId: Long): Boolean = withContext(Dispatchers.Default) {
        requireCurrentCardLedger()
        val database = graph.database
        database.withWriteTransaction {
            requireCurrentCardLedger()
            val removed = database.ledgerDao().unlinkCardStatementPayment(cardId, transactionId)
            requireCurrentCardLedger()
            removed > 0
        }
    }

    private fun requireCurrentCardLedger() {
        check(isCurrentProfileScope && profileId == SharedDataGraph.activeProfileId()) { "This ledger is no longer open." }
    }

    // ── Savings goals ────────────────────────────────────────
    // Goal tracking only: nothing here writes a transaction or moves an account balance.

    /** Every goal, open ones first, newest first. */
    fun getGoals(): List<SharedGoalItem> = try {
        runBlocking { graph.database.goalDao().goalsWithContributions().map { (goal, contributions) -> goal.toGoalItem(contributions) } }
    } catch (_: Throwable) {
        emptyList()
    }

    fun getGoal(id: Long): SharedGoalItem? = try {
        runBlocking { graph.database.goalDao().goalWithContributions(id)?.let { (goal, contributions) -> goal.toGoalItem(contributions) } }
    } catch (_: Throwable) {
        null
    }

    /** The goal's contributions, newest first, each labelled with the goal's currency as read with them. */
    fun getGoalContributions(goalId: Long): List<SharedGoalContributionItem> = try {
        runBlocking {
            val (goal, contributions) = graph.database.goalDao().goalWithContributions(goalId) ?: return@runBlocking emptyList()
            contributions.map {
                SharedGoalContributionItem(it.id, it.goalId, it.amountMinor, goal.currency, it.occurredAtEpochMillis, it.note, it.transactionId)
            }
        }
    } catch (_: Throwable) {
        emptyList()
    }

    /**
     * Saves a new goal. [uid] is made once per form, so a repeated save adds nothing.
     * Null when saved, else why not.
     */
    fun createGoal(
        uid: String,
        name: String,
        targetMinor: Long,
        currency: String,
        alreadySavedMinor: Long,
        dueEpochMillis: Long?
    ): String? = goalResult {
        val now = currentTimeMillis()
        graph.database.goalDao().create(
            SharedGoalEntity(
                uid = uid, name = name, targetMinor = targetMinor, currency = currency,
                alreadySavedMinor = alreadySavedMinor, dueEpochMillis = dueEpochMillis,
                createdAtEpochMillis = now, updatedAtEpochMillis = now
            )
        )
    }

    /** Rewrites the goal's own fields. Its currency can't change once money was put toward it. */
    fun updateGoal(
        id: Long,
        name: String,
        targetMinor: Long,
        currency: String,
        alreadySavedMinor: Long,
        dueEpochMillis: Long?
    ): String? = goalResult {
        graph.database.goalDao().update(id, name, targetMinor, currency, alreadySavedMinor, dueEpochMillis, currentTimeMillis())
    }

    /** An archived goal is kept, with its money, but takes no more. False when the goal is gone. */
    fun setGoalArchived(id: Long, archived: Boolean): Boolean = try {
        runBlocking { graph.database.goalDao().setArchived(id, archived, currentTimeMillis()) } > 0
    } catch (_: Throwable) {
        false
    }

    /** Deletes the goal and its contributions. Deleting it again changes nothing. */
    fun deleteGoal(id: Long): Boolean = try {
        runBlocking { graph.database.goalDao().delete(id) }
        true
    } catch (_: Throwable) {
        false
    }

    /**
     * Puts [amountMinor] in [currency] toward the goal (negative takes it back out). Refused in
     * any currency but the goal's. [uid] is made once per form. Null when saved, else why not.
     */
    fun addGoalContribution(
        uid: String,
        goalId: Long,
        amountMinor: Long,
        currency: String,
        occurredAtEpochMillis: Long,
        note: String?
    ): String? = goalResult {
        graph.database.goalDao().addContribution(
            SharedGoalContributionEntity(
                uid = uid, goalId = goalId, amountMinor = amountMinor, occurredAtEpochMillis = occurredAtEpochMillis,
                note = note?.trim()?.takeIf { it.isNotEmpty() }, createdAtEpochMillis = currentTimeMillis()
            ),
            currency
        )
    }

    /** Null when removed (or already gone), else why not. */
    fun deleteGoalContribution(id: Long): String? = goalResult { graph.database.goalDao().deleteContribution(id) }

    private fun goalResult(write: suspend () -> Unit): String? = try {
        runBlocking { write() }
        null
    } catch (e: InvalidGoalException) {
        e.message
    } catch (t: Throwable) {
        "Couldn't save the goal: ${t.message ?: "Unknown error"}"
    }

    private fun SharedGoalEntity.toGoalItem(contributions: List<SharedGoalContributionEntity>): SharedGoalItem {
        // Every write checks the sum, so it can't overflow here; 0 only guards a damaged row.
        val saved = SavingsGoals.savedMinor(alreadySavedMinor, contributions.map { it.amountMinor }) ?: 0L
        return SharedGoalItem(
            id = id, uid = uid, name = name, targetMinor = targetMinor, currency = currency,
            alreadySavedMinor = alreadySavedMinor, savedMinor = saved, progress = SavingsGoals.fraction(saved, targetMinor),
            dueEpochMillis = dueEpochMillis, isArchived = isArchived, contributionCount = contributions.size,
            createdAtEpochMillis = createdAtEpochMillis
        )
    }

    // ── Loans ────────────────────────────────────────────────
    // Loan tracking only: nothing here writes a transaction or moves an account balance.

    /** Every loan, newest first. */
    fun getLoans(): List<SharedLoanItem> = try {
        runBlocking { graph.database.loanDao().loansWithPayments().map { (loan, payments) -> loan.toLoanItem(payments) } }
    } catch (_: Throwable) {
        emptyList()
    }

    fun getLoan(id: Long): SharedLoanItem? = try {
        runBlocking { graph.database.loanDao().loanWithPayments(id)?.let { (loan, payments) -> loan.toLoanItem(payments) } }
    } catch (_: Throwable) {
        null
    }

    /** The loan's payments, newest first, each labelled with the loan's currency as read with them. */
    fun getLoanPayments(loanId: Long): List<SharedLoanPaymentItem> = try {
        runBlocking {
            val (loan, payments) = graph.database.loanDao().loanWithPayments(loanId) ?: return@runBlocking emptyList()
            payments.map { SharedLoanPaymentItem(it.id, it.loanId, it.amountMinor, loan.currency, it.occurredAtEpochMillis, it.note, it.transactionId) }
        }
    } catch (_: Throwable) {
        emptyList()
    }

    /**
     * Saves a new loan: [isLent] when the money is owed to the user, else they owe it. [uid] is
     * made once per form, so a repeated save adds nothing. Null when saved, else why not.
     */
    fun createLoan(
        uid: String,
        personName: String,
        isLent: Boolean,
        amountMinor: Long,
        currency: String,
        note: String?,
        occurredAtEpochMillis: Long
    ): String? = loanResult {
        val now = currentTimeMillis()
        graph.database.loanDao().create(
            SharedLoanEntity(
                uid = uid, personName = personName, direction = if (isLent) Loans.LENT else Loans.BORROWED,
                amountMinor = amountMinor, currency = currency, note = note?.trim()?.takeIf { it.isNotEmpty() },
                occurredAtEpochMillis = occurredAtEpochMillis, createdAtEpochMillis = now, updatedAtEpochMillis = now
            )
        )
    }

    /** Rewrites the loan's own fields. Its currency can't change once there are payments, nor its amount drop below them. */
    fun updateLoan(
        id: Long,
        personName: String,
        isLent: Boolean,
        amountMinor: Long,
        currency: String,
        note: String?,
        occurredAtEpochMillis: Long
    ): String? = loanResult {
        graph.database.loanDao().update(
            id, personName, if (isLent) Loans.LENT else Loans.BORROWED, amountMinor, currency,
            note?.trim()?.takeIf { it.isNotEmpty() }, occurredAtEpochMillis, currentTimeMillis()
        )
    }

    /** Deletes the loan and its payments. Deleting it again changes nothing. */
    fun deleteLoan(id: Long): Boolean = try {
        runBlocking { graph.database.loanDao().delete(id) }
        true
    } catch (_: Throwable) {
        false
    }

    /**
     * Records [amountMinor] in [currency] as paid back on the loan. Refused in any currency but
     * the loan's, or past what is left. [uid] is made once per form. Null when saved, else why not.
     */
    fun addLoanPayment(
        uid: String,
        loanId: Long,
        amountMinor: Long,
        currency: String,
        occurredAtEpochMillis: Long,
        note: String?
    ): String? = loanResult {
        graph.database.loanDao().addPayment(
            SharedLoanPaymentEntity(
                uid = uid, loanId = loanId, amountMinor = amountMinor, occurredAtEpochMillis = occurredAtEpochMillis,
                note = note?.trim()?.takeIf { it.isNotEmpty() }, createdAtEpochMillis = currentTimeMillis()
            ),
            currency
        )
    }

    /** Null when removed (or already gone), else why not. */
    fun deleteLoanPayment(id: Long): String? = loanResult { graph.database.loanDao().deletePayment(id) }

    private fun loanResult(write: suspend () -> Unit): String? = try {
        runBlocking { write() }
        null
    } catch (e: InvalidLoanException) {
        e.message
    } catch (t: Throwable) {
        "Couldn't save the loan: ${t.message ?: "Unknown error"}"
    }

    private fun SharedLoanEntity.toLoanItem(payments: List<SharedLoanPaymentEntity>): SharedLoanItem {
        // Every write checks the sum, so it can't overflow here; the full amount only guards a damaged row.
        val left = Loans.remainingMinor(amountMinor, payments.map { it.amountMinor }) ?: amountMinor
        return SharedLoanItem(
            id = id, uid = uid, personName = personName, isLent = direction == Loans.LENT, amountMinor = amountMinor,
            currency = currency, paidMinor = amountMinor - left, remainingMinor = left, isSettled = left <= 0L, note = note,
            occurredAtEpochMillis = occurredAtEpochMillis, paymentCount = payments.size,
            lastPaymentEpochMillis = payments.maxOfOrNull { it.occurredAtEpochMillis },
            isArchived = isArchived
        )
    }

    // ── Trips ────────────────────────────────────────────────
    // A trip groups the rows the user put in it ([Trips]). Nothing here changes a transaction,
    // how it counts, or a balance.

    /** Every trip with what it cost, newest first. */
    fun getTrips(): List<SharedTripItem> = try {
        runBlocking {
            val (trips, members) = tripsWithMembers()
            trips.map { it.toTripItem(members[it.id].orEmpty()) }
        }
    } catch (_: Throwable) {
        emptyList()
    }

    fun getTrip(id: Long): SharedTripItem? = try {
        runBlocking {
            val trip = graph.database.tripDao().trip(id) ?: return@runBlocking null
            trip.toTripItem(tripsWithMembers().second[id].orEmpty())
        }
    } catch (_: Throwable) {
        null
    }

    /** The rows in the trip, newest first. */
    fun getTripTransactions(tripId: Long): List<SharedRecentTransactionItem> = try {
        runBlocking { tripsWithMembers().second[tripId].orEmpty().sortedByDescending { it.occurredAtEpochMillis } }
    } catch (_: Throwable) {
        emptyList()
    }

    /**
     * The rows in [period] (the trip's days, from the device calendar) that could be added: not
     * transfers and not in any trip yet, newest first. [Trips.suggested] says which to tick.
     */
    fun getTripCandidates(period: SpendingPeriod): List<SharedRecentTransactionItem> = try {
        runBlocking {
            val rows = graph.transactionRepository.observeTransactions().first().map { it.toItem() }
            val inATrip = graph.database.tripDao().members().map { it.transactionId }.toSet()
            Trips.candidates(rows, period, inATrip)
        }
    } catch (_: Throwable) {
        emptyList()
    }

    /** The trip the row is in, or null when it is in none (or couldn't be read). */
    fun getTransactionTrip(transactionId: Long): SharedTripRef? = try {
        runBlocking { graph.database.tripDao().tripOf(transactionId)?.let { SharedTripRef(it.id, it.name) } }
    } catch (_: Throwable) {
        null
    }

    /** Saves a new trip. [uid] is made once per form, so a repeated save adds nothing. Null when saved, else why not. */
    fun createTrip(
        uid: String, name: String, note: String?, startEpochMillis: Long?, endEpochMillis: Long?,
        automaticAssignment: Boolean = false
    ): String? = tripResult {
        val now = currentTimeMillis()
        graph.database.tripDao().create(
            SharedTripEntity(
                uid = uid, name = name, note = note, startEpochMillis = startEpochMillis, endEpochMillis = endEpochMillis,
                createdAtEpochMillis = now, updatedAtEpochMillis = now, automaticAssignment = automaticAssignment
            )
        )
    }

    /** Rewrites the trip's name, note and dates. Which rows are in it doesn't change. */
    fun updateTrip(
        id: Long, name: String, note: String?, startEpochMillis: Long?, endEpochMillis: Long?,
        automaticAssignment: Boolean = false
    ): String? = tripResult {
        graph.database.tripDao().update(id, name, note, startEpochMillis, endEpochMillis, currentTimeMillis(), automaticAssignment)
    }

    fun stopAutomaticTripAssignment(id: Long): String? = tripResult {
        graph.database.tripDao().stopAutomaticAssignment(id, currentTimeMillis())
    }

    fun getTripExcludedTransactionIds(tripId: Long): List<Long> = try {
        runBlocking { graph.database.tripDao().excludedTransactionIds(tripId) }
    } catch (_: Exception) {
        emptyList()
    }

    /** Deletes the trip; its transactions stay, in no trip. Deleting it again changes nothing. */
    fun deleteTrip(id: Long): Boolean = try {
        runBlocking { graph.database.tripDao().delete(id) }
        true
    } catch (_: Throwable) {
        false
    }

    /** Puts the row in trip [tripId] (moving it from any other), or in none when null. Null when saved, else why not. */
    fun setTransactionTrip(transactionId: Long, tripId: Long?): String? = tripResult {
        graph.database.tripDao().setTrip(transactionId, tripId)
    }

    /**
     * Adds [transactionIds] to the trip in one write. Transfers, deleted rows and rows already in
     * a trip are left as they are. Null when saved, else why not.
     */
    fun addTransactionsToTrip(tripId: Long, transactionIds: List<Long>): String? = tripResult {
        graph.database.tripDao().addAll(tripId, transactionIds)
    }

    private suspend fun tripsWithMembers(): Pair<List<SharedTripEntity>, Map<Long, List<SharedRecentTransactionItem>>> {
        val dao = graph.database.tripDao()
        val trips = dao.trips()
        val tripOf = dao.members().associate { it.transactionId to it.groupId }
        // No row is in a trip: no need to read the whole ledger.
        if (tripOf.isEmpty()) return trips to emptyMap()
        val rows = graph.transactionRepository.observeTransactions().first().map { it.toItem() }
        return trips to rows.mapNotNull { row -> tripOf[row.transactionId]?.let { it to row } }.groupBy({ it.first }, { it.second })
    }

    private fun tripResult(write: suspend () -> Unit): String? = try {
        runBlocking { write() }
        null
    } catch (e: InvalidTripException) {
        e.message
    } catch (e: TransactionGoneException) {
        e.message
    } catch (t: Throwable) {
        "Couldn't save the trip: ${t.message ?: "Unknown error"}"
    }

    private fun SharedTripEntity.toTripItem(members: List<SharedRecentTransactionItem>) = SharedTripItem(
        id = id, uid = uid, name = name, note = note, startEpochMillis = startEpochMillis, endEpochMillis = endEpochMillis,
        transactionCount = members.size, spent = Trips.spent(members), automaticAssignment = automaticAssignment
    )

    // ── Reimbursable expenses ([Reimbursements]) ─────────────
    // A label on money out. Nothing here adds income, changes how a row counts, or moves a balance.

    /**
     * Every live reimbursable expense, waiting or paid back, newest first. Reads only those rows,
     * not the whole ledger. Null when the read failed, so a failure never reads as "none".
     */
    fun getReimbursements(): List<SharedRecentTransactionItem>? = try {
        runBlocking { graph.database.transactionDao().getReimbursable().map { it.toDomain().toItem() } }
    } catch (_: Throwable) {
        null
    }

    /**
     * Marks the row [Reimbursements.PENDING] or [Reimbursements.REIMBURSED], or not a reimbursable
     * expense when [status] is null. Only money out takes a status. False when the row is gone, can't
     * take it, or [status] isn't one of those.
     */
    fun setReimbursementStatus(transactionId: Long, status: String?): Boolean = try {
        val parsed = Reimbursements.parse(status)
        if (status != null && parsed == null) {
            false
        } else {
            runBlocking { graph.database.transactionDao().setReimbursement(transactionId, parsed, currentTimeMillis()) > 0 }
        }
    } catch (_: Throwable) {
        false
    }

    /**
     * Marks every row of the trip that can be one ([Reimbursements.canMark]) as waiting to be paid
     * back, in one write. Null when saved (even if there was nothing to mark), else why not.
     */
    fun markTripReimbursable(tripId: Long): String? = try {
        runBlocking { graph.database.tripDao().markReimbursable(tripId, currentTimeMillis()) }
        null
    } catch (t: Throwable) {
        "Couldn't mark the trip's expenses: ${t.message ?: "Unknown error"}"
    }

    // ── Backup methods ───────────────────────────────────────

    /** The backed-up collections, read in one transaction. Null if the read failed. */
    fun exportBackupSnapshot(): SharedBackupSnapshot? = exportBackupWithIds()?.snapshot

    /** One database snapshot with row IDs for iOS receipt export. IDs never appear in the file. */
    fun exportBackupWithIds(): SharedBackupExport? = try {
        val tables = runBlocking { graph.database.backupDao().read() }
        SharedBackupExport(tables.toSnapshot(), tables.transactions.map { it.id })
    } catch (_: Exception) {
        null
    }

    /**
     * Replaces categories, accounts, budgets, transactions and (when [snapshot] has them) goals,
     * loans and trips with [snapshot] in one transaction.
     * Rows are written as they are, not replayed through manual add. On any failure nothing changes.
     */
    fun restoreBackup(snapshot: SharedBackupSnapshot): SharedBackupRestoreResult {
        return try {
            val ids = runBlocking {
                ImportBankSmsUseCase.withCaptureLock { graph.database.backupDao().replace(snapshot.toTables(currentTimeMillis())) }
            }
            SharedBackupRestoreResult(
                transactions = snapshot.transactions.size,
                categories = snapshot.categories.size,
                budgets = snapshot.budgets.size,
                accounts = snapshot.accounts.size,
                error = null,
                goals = snapshot.goals?.size ?: 0,
                loans = snapshot.loans?.size ?: 0,
                trips = snapshot.trips?.size ?: 0,
                transactionIds = ids
            )
        } catch (t: Throwable) {
            SharedBackupRestoreResult(0, 0, 0, 0, error = t.message ?: "Unknown error")
        }
    }

    fun mergeAndroidBackup(snapshot: SharedBackupSnapshot): SharedBackupMergeResult =
        mergeAndroidBackupWithReceipts(snapshot, emptyList())

    fun mergeAndroidBackupWithReceipts(snapshot: SharedBackupSnapshot, receiptPositions: List<Int>): SharedBackupMergeResult = try {
        runBlocking {
            ImportBankSmsUseCase.withCaptureLock {
                graph.database.backupDao().mergeAndroid(snapshot.toTables(currentTimeMillis()), receiptPositions)
            }
        }
    } catch (_: Exception) {
        SharedBackupMergeResult(error = "The backup could not be merged. Nothing was imported.")
    }

    // ── Analytics methods ────────────────────────────────────

    /**
     * Converts amounts into [baseCurrency] with the stored exchange rates (any age:
     * a stale rate beats dropping the amount, as on Android). Currencies with no
     * rate stay unconverted and must be shown on their own.
     */
    fun currencyConverter(baseCurrency: String): CurrencyConverter {
        val rates = try {
            runBlocking { graph.exchangeRateRepository.observeAll().first() }
        } catch (_: Throwable) {
            emptyList()
        }
        return CurrencyConverter.fromRates(baseCurrency, rates.map { Triple(it.fromCurrency, it.toCurrency, it.rateMicros) })
    }

    fun exchangeRates(baseCurrency: String): List<SharedRateQuote> = runCatching {
        runBlocking {
            graph.exchangeRateRepository.observeAll().first()
                .filter { it.toCurrency == baseCurrency }
                .map { SharedRateQuote(it.fromCurrency, it.rateMicros, it.updatedAtEpochMillis, it.expiresAtEpochMillis, it.isCustomRate) }
                .sortedBy { it.currency }
        }
    }.getOrDefault(emptyList())

    fun saveMarketExchangeRates(
        baseCurrency: String,
        quotes: List<SharedRateQuote>
    ): Boolean = runCatching {
        require(quotes.isNotEmpty())
        val rows = quotes.map { rate -> rateEntity(baseCurrency, rate.copy(isManual = false)) }
        runBlocking { graph.database.exchangeRateDao().refreshMarketRates(rows) }
    }.isSuccess

    fun saveManualExchangeRate(baseCurrency: String, currency: String, rateMicros: Long): Boolean = runCatching {
        val quote = SharedRateQuote(currency, rateMicros, currentTimeMillis(), Long.MAX_VALUE, isManual = true)
        runBlocking { graph.database.exchangeRateDao().upsert(rateEntity(baseCurrency, quote)) }
    }.isSuccess

    fun removeManualExchangeRate(baseCurrency: String, currency: String): Boolean = runCatching {
        runBlocking { graph.database.exchangeRateDao().removeCustom(currency, baseCurrency) }
    }.isSuccess

    private fun rateEntity(baseCurrency: String, quote: SharedRateQuote): SharedExchangeRateEntity {
        val currencyCode = Regex("[A-Z]{3}")
        require(baseCurrency.matches(currencyCode) && quote.currency.matches(currencyCode) && quote.currency != baseCurrency)
        require(quote.rateMicros in 1L..900_000_000_000L && quote.updatedAtEpochMillis in 1L..quote.expiresAtEpochMillis)
        return SharedExchangeRateEntity(
            fromCurrency = quote.currency,
            toCurrency = baseCurrency,
            rateMicros = quote.rateMicros,
            provider = if (quote.isManual) "manual" else "ExchangeRate-API",
            updatedAtEpochMillis = quote.updatedAtEpochMillis,
            expiresAtEpochMillis = quote.expiresAtEpochMillis,
            isCustomRate = quote.isManual
        )
    }

    /**
     * Spend, income and net of [period], per currency: the one figure Home, Analytics
     * and the chat show for a period ([PeriodSpending]).
     */
    fun getPeriodTotals(period: SpendingPeriod): PeriodTotals {
        val rows = try {
            runBlocking { graph.transactionRepository.observeTransactions().first().map { it.toItem() } }
        } catch (_: Throwable) {
            emptyList()
        }
        return PeriodSpending.totals(rows, period)
    }

    fun addSubscriptionAndLoadHome(
        merchantName: String,
        amountMinor: Long,
        category: String? = null,
        currency: String = "INR"
    ): SharedHomeSnapshot = safeSnapshot {
        runBlocking {
            val now = com.pennywiseai.shared.data.util.currentTimeMillis()
            graph.subscriptionRepository.upsert(
                SharedSubscriptionEntity(
                    merchantName = merchantName,
                    amountMinor = amountMinor,
                    category = category,
                    currency = currency,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now
                )
            )
            loadHomeSnapshot()
        }
    }

    // ── Subscription CRUD methods ──────────────────────────────

    /** Expenses consumed by bill totals, reminders and integrations. */
    fun getAllSubscriptions(): List<SharedSubscriptionItem> = subscriptionItems(includeIncome = false)

    fun getSubscriptionSchedules(): List<SharedSubscriptionItem> = subscriptionItems(includeIncome = true)

    private fun subscriptionItems(includeIncome: Boolean): List<SharedSubscriptionItem> {
        return try {
            runBlocking {
                graph.subscriptionRepository.observeAll().first()
                    .filter { includeIncome || it.isExpense }.map { it.toSubscriptionItem() }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun createSubscription(
        merchantName: String,
        amountMinor: Long,
        category: String? = null,
        currency: String = "INR",
        nextPaymentEpochMillis: Long? = null,
        billingCadence: String? = null,
        automaticallyMatch: Boolean = false,
        direction: String = "EXPENSE"
    ): Boolean {
        return try {
            runBlocking {
                val now = currentTimeMillis()
                val cadence = SubscriptionCadence.parse(billingCadence)
                require(billingCadence == null || cadence != null)
                require(SharedSubscriptionEntity.validDirection(direction))
                require(!automaticallyMatch || (cadence != null && nextPaymentEpochMillis != null))
                require(direction == "EXPENSE" || (!automaticallyMatch && amountMinor > 0 && nextPaymentEpochMillis != null))
                graph.subscriptionRepository.upsert(
                    SharedSubscriptionEntity(
                        merchantName = merchantName.trim(),
                        amountMinor = amountMinor,
                        category = category,
                        currency = currency,
                        nextPaymentEpochMillis = nextPaymentEpochMillis,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                        billingCadence = cadence?.name,
                        billingAnchorDay = nextPaymentEpochMillis?.let {
                            SubscriptionRecognition.day(it, TimeZone.currentSystemDefault()).day
                        },
                        automaticallyMatch = automaticallyMatch,
                        direction = direction
                    )
                )
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun updateSubscription(
        id: Long,
        merchantName: String,
        amountMinor: Long,
        category: String? = null,
        currency: String = "INR",
        nextPaymentEpochMillis: Long? = null,
        billingCadence: String? = null,
        automaticallyMatch: Boolean = false,
        expectedUpdatedAtEpochMillis: Long? = null,
        direction: String? = null
    ): Boolean {
        return try {
            runBlocking {
                val cadence = SubscriptionCadence.parse(billingCadence)
                require(billingCadence == null || cadence != null)
                require(!automaticallyMatch || (cadence != null && nextPaymentEpochMillis != null))
                val database = graph.database
                database.withWriteTransaction {
                    val dao = database.subscriptionDao()
                    val existing = dao.getById(id) ?: return@withWriteTransaction false
                    val updatedDirection = direction ?: existing.direction
                    require(SharedSubscriptionEntity.validDirection(updatedDirection))
                    require(updatedDirection == "EXPENSE" || (!automaticallyMatch && amountMinor > 0 && nextPaymentEpochMillis != null))
                    if (expectedUpdatedAtEpochMillis != null && existing.updatedAtEpochMillis != expectedUpdatedAtEpochMillis) {
                        return@withWriteTransaction false
                    }
                    val anchor = existing.billingAnchorDay.takeIf { existing.nextPaymentEpochMillis == nextPaymentEpochMillis }
                        ?: nextPaymentEpochMillis?.let { SubscriptionRecognition.day(it, TimeZone.currentSystemDefault()).day }
                    val sameBill = merchantName.trim().equals(existing.merchantName, ignoreCase = true) &&
                        currency.equals(existing.currency, ignoreCase = true) && existing.direction == updatedDirection
                    dao.update(
                        existing.copy(
                            merchantName = merchantName.trim(),
                            amountMinor = amountMinor,
                            category = category,
                            currency = currency,
                            nextPaymentEpochMillis = nextPaymentEpochMillis,
                            updatedAtEpochMillis = maxOf(currentTimeMillis(), existing.updatedAtEpochMillis + 1),
                            billingCadence = cadence?.name,
                            billingAnchorDay = anchor,
                            automaticallyMatch = automaticallyMatch,
                            lastPaidAtEpochMillis = existing.lastPaidAtEpochMillis.takeIf { sameBill },
                            direction = updatedDirection
                        )
                    )
                    true
                }
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun deleteSubscription(id: Long): Boolean {
        return try {
            runBlocking {
                graph.subscriptionRepository.deleteById(id)
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    // ── Rule CRUD methods ──────────────────────────────────────

    @Throws(Exception::class)
    suspend fun mergeImportedRules(rules: List<SharedRuleItem>): Int = withContext(Dispatchers.Default) {
        graph.database.ledgerDao().mergeImportedRules(rules, currentTimeMillis())
    }

    @Throws(Exception::class)
    suspend fun previewHistoricalCategoryRule(rule: SharedRuleItem): List<SharedRecentTransactionItem> =
        withContext(Dispatchers.Default) {
            val zone = TimeZone.currentSystemDefault()
            graph.transactionRepository.observeTransactions().first().mapNotNull { row ->
                if (row.transactionType.name == "TRANSFER" || row.splits.isNotEmpty()) return@mapNotNull null
                val subject = SharedRuleEvaluator.Subject(
                    row.merchantName, row.bankName, row.category, row.transactionType.name, row.amountMinor, row.currency,
                    RuleCalendarTime.storedOrDate(row.ruleLocalTimestamp, row.occurredAtEpochMillis, zone),
                    accountKey = RuleAccountIdentity.ledgerKey(row.bankName, row.accountLast4, row.transactionHash)
                )
                if (SharedRuleEvaluator.historicalCategory(rule, subject, row.note) == null) null else row.toItem()
            }
        }

    @Throws(Exception::class)
    suspend fun applyHistoricalCategoryRule(rule: SharedRuleItem, transactionIds: List<Long>): Int =
        withContext(Dispatchers.Default) {
            graph.database.ledgerDao().applyHistoricalCategoryRule(rule, transactionIds, currentTimeMillis())
        }

    @Throws(Exception::class)
    suspend fun ruleUsage(): List<SharedRuleUsage> = withContext(Dispatchers.Default) {
        graph.database.ruleApplicationDao().usage()
    }

    @Throws(Exception::class)
    suspend fun recentRuleApplications(ruleId: String?): List<SharedRuleHistoryItem> = withContext(Dispatchers.Default) {
        graph.database.ruleApplicationDao().recent(ruleId).mapNotNull { row ->
            val fields = runCatching { Json.decodeFromString<List<String>>(row.fieldsModifiedJson) }.getOrNull()
                ?: return@mapNotNull null
            SharedRuleHistoryItem(row.id, row.ruleName, row.appliedAtEpochMillis, "CATEGORY" in fields, "TYPE" in fields, "TAGS" in fields)
        }
    }

    fun getAllRules(): List<SharedRuleItem> {
        return try {
            runBlocking {
                graph.ruleRepository.observeRules().first().map { it.toRuleItem() }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun createRule(
        name: String,
        conditionsJson: String,
        actionsJson: String,
        priority: Int
    ): Boolean {
        return try {
            runBlocking {
                val now = currentTimeMillis()
                val id = "rule_${currentTimeMillis()}"
                graph.ruleRepository.upsertRule(
                    com.pennywiseai.shared.data.local.entity.SharedRuleEntity(
                        id = id,
                        name = name.trim(),
                        conditionsJson = conditionsJson,
                        actionsJson = actionsJson,
                        isActive = true,
                        isSystemTemplate = false,
                        priority = priority,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now
                    )
                )
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun updateRule(
        id: String,
        name: String,
        conditionsJson: String,
        actionsJson: String,
        isEnabled: Boolean,
        priority: Int
    ): Boolean {
        return try {
            runBlocking {
                val existing = graph.ruleRepository.observeRules().first().firstOrNull { it.id == id }
                    ?: return@runBlocking false
                graph.ruleRepository.upsertRule(
                    existing.copy(
                        name = name.trim(),
                        conditionsJson = conditionsJson,
                        actionsJson = actionsJson,
                        isActive = isEnabled,
                        priority = priority,
                        updatedAtEpochMillis = currentTimeMillis()
                    )
                )
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun toggleRule(id: String, isEnabled: Boolean): Boolean {
        return try {
            runBlocking {
                val rules = graph.ruleRepository.observeRules().first()
                val existing = rules.firstOrNull { it.id == id } ?: return@runBlocking false
                graph.ruleRepository.upsertRule(
                    existing.copy(
                        isActive = isEnabled,
                        updatedAtEpochMillis = currentTimeMillis()
                    )
                )
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun deleteRule(id: String): Boolean {
        return try {
            runBlocking {
                graph.ruleRepository.deleteRuleById(id)
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun com.pennywiseai.shared.data.local.entity.SharedRuleEntity.toRuleItem() =
        SharedRuleItem(
            id = id,
            name = name,
            conditionsJson = conditionsJson,
            actionsJson = actionsJson,
            isEnabled = isActive,
            priority = priority
        )

    private fun SharedSubscriptionEntity.toSubscriptionItem() =
        SharedSubscriptionItem(
            id = id,
            merchantName = merchantName,
            amountMinor = amountMinor,
            category = category,
            currency = currency,
            state = state,
            nextPaymentEpochMillis = nextPaymentEpochMillis,
            createdAtEpochMillis = createdAtEpochMillis,
            billingCadence = billingCadence,
            billingAnchorDay = billingAnchorDay,
            automaticallyMatch = automaticallyMatch,
            lastPaidAtEpochMillis = lastPaidAtEpochMillis,
            updatedAtEpochMillis = updatedAtEpochMillis,
            direction = direction
        )

    private suspend fun loadHomeSnapshot(
        lastError: String? = null,
        imported: Int = 0,
        parsed: Int = 0,
        skipped: Int = 0
    ): SharedHomeSnapshot {
        val categories = graph.categoryRepository.observeCategories().first().map { it.name }
        val transactions = graph.transactionRepository.observeTransactions().first()
        val subscriptions = graph.subscriptionRepository.observeAll().first().filter { it.isExpense }
        val budgets = graph.budgetRepository.observeBudgets().first()
        val accounts = graph.accountRepository.observeBalances().first()
        val recentTransactions = transactions.take(10).map { it.toItem() }

        return SharedHomeSnapshot(
            categories = categories,
            recentTransactions = recentTransactions,
            transactionCount = transactions.size,
            subscriptionCount = subscriptions.size,
            budgetCount = budgets.size,
            accountCount = accounts.size,
            lastImportImported = imported,
            lastImportParsed = parsed,
            lastImportSkipped = skipped,
            lastError = lastError
        )
    }

    private fun parseType(value: String): com.pennywiseai.shared.data.model.SharedTransactionType {
        return com.pennywiseai.shared.data.model.SharedTransactionType.entries.firstOrNull {
            it.name.equals(value, ignoreCase = true)
        } ?: com.pennywiseai.shared.data.model.SharedTransactionType.EXPENSE
    }

    private inline fun safeSnapshot(block: () -> SharedHomeSnapshot): SharedHomeSnapshot {
        return try {
            block()
        } catch (t: Throwable) {
            SharedHomeSnapshot(
                categories = listOf("Others"),
                recentTransactions = emptyList(),
                transactionCount = 0,
                subscriptionCount = 0,
                budgetCount = 0,
                accountCount = 0,
                lastImportImported = 0,
                lastImportParsed = 0,
                lastImportSkipped = 0,
                lastError = "Shared error: ${t.message ?: "Unknown"}"
            )
        }
    }

    private fun com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity.toAccountItem() =
        SharedAccountItem(
            bankName = bankName,
            accountLast4 = accountLast4,
            balanceMinor = balanceMinor,
            currency = currency,
            accountType = accountType,
            isCreditCard = isCreditCard,
            lastUpdatedEpochMillis = timestampEpochMillis,
            lowBalanceThresholdMinor = lowBalanceThresholdMinor
        )

    private fun com.pennywiseai.shared.data.local.entity.SharedCardEntity.toCardItem() =
        SharedCardItem(
            id = id,
            cardLast4 = cardLast4,
            cardType = cardType,
            bankName = bankName,
            accountLast4 = accountLast4,
            isActive = isActive,
            lastBalanceMinor = lastBalanceMinor,
            currency = currency,
            statementSettings = statementSettings,
            reportedCredit = reportedCredit
        )

    private fun com.pennywiseai.shared.data.model.SharedCategory.toCategoryItem() =
        SharedCategoryItem(
            id = id,
            name = name,
            colorHex = colorHex,
            isSystem = isSystem,
            isIncome = isIncome,
            displayOrder = displayOrder,
            parentId = parentId
        )
}

private const val BALANCE_HISTORY_PAGE_SIZE = 50
