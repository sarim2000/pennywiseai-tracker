package com.pennywiseai.shared.data.backup

import com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity
import com.pennywiseai.shared.data.local.entity.SharedAccountCaptureAliasEntity
import com.pennywiseai.shared.data.local.entity.SharedAccountCaptureAliasEntity.Companion.canonicalBank
import com.pennywiseai.shared.data.local.entity.SharedBudgetCategoryEntity
import com.pennywiseai.shared.data.local.entity.SharedBudgetEntity
import com.pennywiseai.shared.data.local.entity.SharedCardEntity
import com.pennywiseai.shared.data.local.entity.SharedCategoryEntity
import com.pennywiseai.shared.data.local.entity.SharedGoalContributionEntity
import com.pennywiseai.shared.data.local.entity.SharedGoalEntity
import com.pennywiseai.shared.data.local.entity.SharedLoanEntity
import com.pennywiseai.shared.data.local.entity.SharedLoanPaymentEntity
import com.pennywiseai.shared.data.local.entity.SharedMerchantAliasEntity
import com.pennywiseai.shared.data.local.entity.SharedMerchantMappingEntity
import com.pennywiseai.shared.data.local.entity.SharedRecurringTemplateEntity
import com.pennywiseai.shared.data.local.entity.SharedRuleEntity
import com.pennywiseai.shared.data.local.entity.SharedSubscriptionEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionSplitEntity
import com.pennywiseai.shared.data.local.entity.SharedTripEntity
import com.pennywiseai.shared.data.local.entity.accountSupportsLowBalanceAlert
import com.pennywiseai.shared.data.model.SharedTransactionSplit
import com.pennywiseai.shared.data.model.SharedTransactionType
import com.pennywiseai.shared.domain.merchants.MerchantAliasNames
import com.pennywiseai.shared.domain.money.BudgetCycles
import com.pennywiseai.shared.domain.money.SubscriptionCadence
import com.pennywiseai.shared.domain.reimbursements.Reimbursements
import com.pennywiseai.shared.domain.rules.RuleCalendarTime
import com.pennywiseai.shared.domain.tags.Tags

/**
 * The collections an iOS backup holds, in today's minor units, each transaction with its
 * split parts. Restore writes them as they are (no manual-add path, so no balance or rule side
 * effects) and replaces what the database holds for each, all in one Room transaction. An older
 * backup leaves subscriptions, rules and cards alone when [extras] is absent. [goals] is null for a backup made before goals were kept: the
 * goals on this device then stay as they are. [loans] is null the same way for a backup made
 * before loans were kept, and [trips] for one made before trips (whose rows come back in no trip).
 */
data class SharedBackupSnapshot(
    val categories: List<SharedBackupCategory>,
    val accounts: List<SharedBackupAccount>,
    val budgets: List<SharedBackupBudget>,
    val transactions: List<SharedBackupTransaction>,
    val goals: List<SharedBackupGoal>? = null,
    val loans: List<SharedBackupLoan>? = null,
    val trips: List<SharedBackupTrip>? = null,
    val extras: SharedBackupExtras? = null
) {
    /** Native preview uses the same statement-payment rules as the atomic Room restore. */
    fun hasValidCardStatementPayments(): Boolean {
        if (extras?.cardStatementPayments.isNullOrEmpty()) return true
        return runCatching { toTables(nowEpochMillis = 0).hasValidCardStatementPayments() }.getOrDefault(false)
    }

    fun hasValidRuleLocalTimestamps(): Boolean =
        transactions.all { row -> row.ruleLocalTimestamp == null || RuleCalendarTime.parse(row.ruleLocalTimestamp) != null }

    fun hasValidMerchantMappings(): Boolean = extras?.merchantMappings.orEmpty().let { rows ->
        rows.all { it.merchantName.isNotBlank() && it.category.isNotBlank() } &&
            rows.map { it.merchantName }.toSet().size == rows.size
    }
}

/** The transaction order in this consistent read also identifies which private files to export. */
data class SharedBackupExport(val snapshot: SharedBackupSnapshot, val transactionIds: List<Long>)

/** A missing collection leaves the stored rows alone. A present empty list replaces them with none. */
data class SharedBackupExtras(
    val subscriptions: List<SharedSubscriptionEntity>? = null,
    val rules: List<SharedRuleEntity>? = null,
    val cards: List<SharedCardEntity>? = null,
    val recurringTemplates: List<SharedRecurringTemplateEntity>? = null,
    val merchantAliases: List<SharedMerchantAliasEntity>? = null,
    val billShares: List<SharedBackupBillShare>? = null,
    /** Legacy replacement archives clear routes along with the balances they replace. */
    val accountCaptureAliases: List<SharedAccountCaptureAliasEntity>? = null,
    val cardStatementPayments: List<SharedBackupCardStatementPayment>? = null,
    val merchantMappings: List<SharedMerchantMappingEntity>? = null,
    val manualExchangeRates: List<SharedBackupManualExchangeRate>? = null
)

internal fun List<SharedAccountCaptureAliasEntity>.eligibleForAccounts(
    balances: List<SharedAccountBalanceEntity>,
    cards: List<SharedCardEntity>
): List<SharedAccountCaptureAliasEntity> {
    val latest = balances.sortedWith(compareBy({ it.timestampEpochMillis }, { it.id }))
        .associateBy { it.bankName to it.accountLast4 }
    val live = latest.keys.mapTo(mutableSetOf()) { (bank, suffix) -> canonicalBank(bank) to suffix }
    cards.mapTo(live) { canonicalBank(it.bankName) to it.cardLast4 }
    val used = mutableSetOf<Triple<String, String, String>>()
    return filter { alias ->
        val target = latest[alias.targetBank to alias.targetLast4]
        alias.isWellFormed() && target != null && !target.isCreditCard &&
            target.currency.equals(alias.currency, true) && (alias.sourceBank to alias.sourceLast4) !in live &&
            used.add(Triple(alias.sourceBank, alias.sourceLast4, alias.currency))
    }
}

/** Principal is already stored on the loan. The share preserves its source and provenance. */
data class SharedBackupBillShare(
    val uid: String = "",
    val loanUid: String = "",
    val amountMinor: Long = 0,
    val currency: String = "INR",
    val occurredAtEpochMillis: Long = 0,
    val sourceTransactionIndex: Int? = null
)

/**
 * A trip, without its rows: each transaction names the trip it is in ([SharedBackupTransaction.tripUid]).
 * First and last days are UTC midnight of each date. The last day can be open-ended.
 */
data class SharedBackupTrip(
    val uid: String,
    val name: String,
    val note: String?,
    val startEpochMillis: Long?,
    val endEpochMillis: Long?,
    val createdAtEpochMillis: Long,
    val automaticAssignment: Boolean = false,
    val exclusions: List<SharedBackupTripExclusion> = emptyList()
)

/** Hash-backed opt-outs work across imports. Hashless rows use a position in the same backup. */
data class SharedBackupTripExclusion(
    val transactionHash: String? = null,
    val sourceTransactionIndex: Int? = null
)

/**
 * Money lent ([direction] `LENT`) or borrowed (`BORROWED`) with what was paid back, in its
 * [currency]. Uids are kept through a restore.
 */
data class SharedBackupLoan(
    val uid: String,
    val personName: String,
    val direction: String,
    val amountMinor: Long,
    val currency: String,
    val note: String?,
    val occurredAtEpochMillis: Long,
    val createdAtEpochMillis: Long,
    val payments: List<SharedBackupLoanPayment>,
    val isArchived: Boolean = false
)

/** Money paid back on a loan, above zero and in the loan's currency. */
data class SharedBackupLoanPayment(
    val uid: String,
    val amountMinor: Long,
    val occurredAtEpochMillis: Long,
    val note: String?,
    /** Zero-based position in this backup's transaction array. */
    val sourceTransactionIndex: Int? = null
)

/** A savings goal with what was put toward it, in its [currency]. Uids are kept through a restore. */
data class SharedBackupGoal(
    val uid: String,
    val name: String,
    val targetMinor: Long,
    val currency: String,
    val alreadySavedMinor: Long,
    val dueEpochMillis: Long?,
    val isArchived: Boolean,
    val createdAtEpochMillis: Long,
    val contributions: List<SharedBackupGoalContribution>
)

/** Money put toward a goal (positive) or taken out (negative), in the goal's currency. */
data class SharedBackupGoalContribution(
    val uid: String,
    val amountMinor: Long,
    val occurredAtEpochMillis: Long,
    val note: String?,
    /** Zero-based position in this backup's transaction array. */
    val sourceTransactionIndex: Int? = null
)

data class SharedBackupCategory(
    val name: String,
    val colorHex: String,
    val isIncome: Boolean,
    val isSystem: Boolean,
    val displayOrder: Int,
    val parentName: String? = null
)

internal fun List<SharedBackupCategory>.validCategoryParents(): Map<String, String> {
    val names = groupBy { it.name }
    return mapNotNull { child ->
        val parent = child.parentName?.let { names[it]?.singleOrNull() } ?: return@mapNotNull null
        if (child.isSystem || child.name == parent.name || parent.parentName != null ||
            names[child.name]?.size != 1 || child.isIncome != parent.isIncome
        ) return@mapNotNull null
        child.name to parent.name
    }.toMap()
}

/** The account's latest balance, restored as one balance snapshot taken at [updatedAtEpochMillis]. */
data class SharedBackupAccount(
    val bankName: String,
    val accountLast4: String,
    val balanceMinor: Long,
    val currency: String,
    val accountType: String?,
    val isCreditCard: Boolean,
    val updatedAtEpochMillis: Long,
    /** Set on an account opened in the app, which keeps following its transactions after a restore. */
    val openingBalanceMinor: Long? = null,
    val lowBalanceThresholdMinor: Long? = null
)

/** [startEpochMillis] inclusive, [endEpochMillis] exclusive, as the budget editor writes them. */
data class SharedBackupBudget(
    val name: String,
    val limitMinor: Long,
    val periodType: String,
    val groupType: String,
    val currency: String,
    val isActive: Boolean,
    val startEpochMillis: Long,
    val endEpochMillis: Long,
    val categoryLimits: List<SharedBackupBudgetCategory>,
    val repeatAnchor: Int? = null,
    val rolloverSinceEpochMillis: Long? = null,
    val weekendRegion: String = ""
)

data class SharedBackupBudgetCategory(
    val categoryName: String,
    val limitMinor: Long,
    val matchType: String? = null
) {
    internal val bucketKey: Pair<String?, String> get() = matchType to if (matchType == null) categoryName else ""
}

internal const val INVESTMENT_BUDGET_TYPE = "INVESTMENT"
internal const val INVESTMENT_BUDGET_LABEL = "Investments"
internal const val IOS_ORIGINAL_BUDGET_CATEGORY = "iosOriginalCategoryName"

/** Android v1.3 keys a budget's categories on their labels, including the labels used for transaction types. */
internal fun androidTypedBudgetLabel(label: String, occupied: Set<String>): String {
    if (label !in occupied) return label
    val base = "$label (transaction type)"
    if (base !in occupied) return base
    return generateSequence(2) { it + 1 }.map { "$base $it" }.first { it !in occupied }
}

/**
 * [transactionHash] and [reference] keep a restored SMS row from being imported again.
 * [balanceAfterMinor] is the account balance the SMS reported, in this row's [currency].
 * [isRefund] and [excludedFromAnalytics] are how the row counts in the figures; a backup
 * written before they existed has neither. [splits] are its parts by category, in its currency
 * and adding up to its amount; empty when it isn't split, and in any backup made before splits.
 * [transferPairId] links the two legs of a transfer between the user's accounts ([isTransferIn]
 * on the side the money arrives); null on any other row, and in any backup made before transfers.
 * [tags] are the names of the tags it carries; empty in any backup made before tags.
 * [tripUid] is the trip it is in; null when it is in none, and in any backup made before trips.
 * [reimbursementStatus] is PENDING or REIMBURSED on money out someone pays back; null when it
 * isn't one, and in any backup made before reimbursements.
 */
data class SharedBackupTransaction(
    val merchantName: String,
    val category: String,
    val amountMinor: Long,
    val currency: String,
    val transactionType: String,
    val occurredAtEpochMillis: Long,
    val note: String?,
    val bankName: String?,
    val accountLast4: String?,
    val transactionHash: String?,
    val reference: String?,
    val balanceAfterMinor: Long?,
    val isRefund: Boolean = false,
    val excludedFromAnalytics: Boolean = false,
    val splits: List<SharedTransactionSplit> = emptyList(),
    val transferPairId: String? = null,
    val isTransferIn: Boolean = false,
    val tags: List<String> = emptyList(),
    val tripUid: String? = null,
    val reimbursementStatus: String? = null,
    val ruleLocalTimestamp: String? = null
)

/** What a restore wrote, or why it wrote nothing. */
data class SharedBackupRestoreResult(
    val transactions: Int,
    val categories: Int,
    val budgets: Int,
    val accounts: Int,
    val error: String?,
    val goals: Int = 0,
    val loans: Int = 0,
    val trips: Int = 0,
    val transactionIds: List<Long> = emptyList()
)

/** Rows added by a merge, distinct from rows already on this device or rejected at commit. */
data class SharedBackupMergeResult(
    val transactions: Int = 0,
    val categories: Int = 0,
    val accounts: Int = 0,
    val budgets: Int = 0,
    val goals: Int = 0,
    val loans: Int = 0,
    val trips: Int = 0,
    val subscriptions: Int = 0,
    val cards: Int = 0,
    val existingRows: Int = 0,
    val skippedRows: Int = 0,
    val error: String? = null,
    val recurringTemplates: Int = 0,
    val merchantAliases: Int = 0,
    val unlinkedMovements: Int = 0,
    /** Requested archive positions mapped to committed live rows. Tombstones never receive attachments. */
    val receiptTransactions: List<SharedBackupReceiptTarget> = emptyList(),
    val billShares: Int = 0,
    val merchantMappings: Int = 0,
    val rules: Int = 0,
    val manualExchangeRates: Int = 0
)

data class SharedBackupReceiptTarget(val transactionIndex: Int, val transactionId: Long)

/**
 * Rows for one restore. Budget ids are assigned on insert, so each budget carries its own limits.
 * [transactionSplits] runs alongside [transactions]: entry i holds row i's parts (empty when it
 * isn't split), whose transaction id is filled in once the row exists.
 */
internal data class SharedBackupTables(
    val categories: List<SharedCategoryEntity>,
    val accounts: List<SharedAccountBalanceEntity>,
    val budgets: List<Pair<SharedBudgetEntity, List<SharedBudgetCategoryEntity>>>,
    val transactions: List<SharedTransactionEntity>,
    val transactionSplits: List<List<SharedTransactionSplitEntity>> = emptyList(),
    /** Alongside [transactions] the same way: entry i holds the tag names row i carries. */
    val transactionTags: List<List<String>> = emptyList(),
    /** Null leaves the stored goals alone. Goal ids are assigned on insert, so each goal carries its contributions. */
    val goals: List<Pair<SharedGoalEntity, List<SharedGoalContributionEntity>>>? = null,
    /** Null leaves the stored loans alone. Loan ids are assigned on insert, so each loan carries its payments. */
    val loans: List<Pair<SharedLoanEntity, List<SharedLoanPaymentEntity>>>? = null,
    /** Null leaves the stored trips alone (their rows are replaced, so they are left with none). */
    val trips: List<SharedTripEntity>? = null,
    /** Alongside [transactions] the same way: entry i is the uid of the trip row i is in, or null. */
    val transactionTrips: List<String?> = emptyList(),
    val extras: SharedBackupExtras? = null,
    val goalSourcePositions: Map<String, Int> = emptyMap(),
    val loanSourcePositions: Map<String, Int> = emptyMap(),
    val tripExclusions: Map<String, List<SharedBackupTripExclusion>> = emptyMap(),
    val categoryParents: Map<String, String> = emptyMap()
)

/** [value] in any case. A type this build doesn't know refuses the file rather than restoring the row as an expense. */
private fun backupType(value: String): SharedTransactionType =
    SharedTransactionType.entries.firstOrNull { it.name == value.uppercase() }
        ?: throw IllegalArgumentException("A transaction in this backup has a type this app doesn't know")

internal fun SharedBackupSnapshot.toTables(nowEpochMillis: Long): SharedBackupTables = SharedBackupTables(
    categories = categories.map {
        SharedCategoryEntity(
            name = it.name,
            colorHex = it.colorHex,
            isSystem = it.isSystem,
            isIncome = it.isIncome,
            displayOrder = it.displayOrder,
            createdAtEpochMillis = nowEpochMillis,
            updatedAtEpochMillis = nowEpochMillis
        )
    },
    categoryParents = categories.validCategoryParents().also {
        require(it.size == categories.count { category -> category.parentName != null }) {
            "A category in this backup has an invalid parent"
        }
    },
    accounts = accounts.map {
        require(it.lowBalanceThresholdMinor == null ||
            (it.lowBalanceThresholdMinor >= 0 && accountSupportsLowBalanceAlert(it.isCreditCard, it.accountType)))
        SharedAccountBalanceEntity(
            bankName = it.bankName,
            accountLast4 = it.accountLast4,
            timestampEpochMillis = it.updatedAtEpochMillis,
            balanceMinor = it.balanceMinor,
            isCreditCard = it.isCreditCard,
            accountType = it.accountType,
            currency = it.currency,
            createdAtEpochMillis = nowEpochMillis,
            openingBalanceMinor = it.openingBalanceMinor,
            lowBalanceThresholdMinor = it.lowBalanceThresholdMinor
        )
    },
    budgets = budgets.mapIndexed { index, budget ->
        require(budget.repeatAnchor == null || BudgetCycles.supportsAnchor(budget.periodType, budget.repeatAnchor))
        val limits = budget.categoryLimits
        require(limits.all {
            it.matchType == null || (it.matchType == INVESTMENT_BUDGET_TYPE && it.categoryName.isNotBlank() && it.limitMinor >= 0)
        }) { "A transaction-type budget bucket in this backup is invalid or unsupported." }
        require(limits.distinctBy { it.bucketKey }.size == limits.size) { "A budget in this backup repeats a bucket." }
        SharedBudgetEntity(
            name = budget.name,
            limitMinor = budget.limitMinor,
            periodType = budget.periodType,
            startEpochMillis = budget.startEpochMillis,
            endEpochMillis = budget.endEpochMillis,
            repeatAnchor = budget.repeatAnchor,
            rolloverSinceEpochMillis = budget.rolloverSinceEpochMillis?.takeIf { budget.repeatAnchor != null && budget.groupType == "LIMIT" },
            weekendRegion = budget.weekendRegion,
            isActive = budget.isActive,
            groupType = budget.groupType,
            currency = budget.currency,
            createdAtEpochMillis = nowEpochMillis,
            // The list sorts newest first; one millisecond apart keeps the backup's order.
            updatedAtEpochMillis = nowEpochMillis - index
        ) to limits.map {
            // budgetId is filled in once the budget row exists.
            SharedBudgetCategoryEntity(
                budgetId = 0, categoryName = it.categoryName, budgetAmountMinor = it.limitMinor, matchType = it.matchType.orEmpty()
            )
        }
    },
    transactions = transactions.map {
        val type = backupType(it.transactionType)
        // Only a TRANSFER can be a leg.
        val pairId = if (type == SharedTransactionType.TRANSFER) it.transferPairId else null
        SharedTransactionEntity(
            amountMinor = it.amountMinor,
            merchantName = it.merchantName,
            category = it.category,
            transactionType = type.name,
            occurredAtEpochMillis = it.occurredAtEpochMillis,
            note = it.note,
            currency = it.currency,
            transactionHash = it.transactionHash,
            reference = it.reference,
            bankName = it.bankName,
            accountLast4 = it.accountLast4,
            balanceAfterMinor = it.balanceAfterMinor,
            // Only INCOME can be a refund, whatever the file says.
            isRefund = it.isRefund && type == SharedTransactionType.INCOME,
            excludedFromAnalytics = it.excludedFromAnalytics,
            transferPairId = pairId,
            isTransferIn = it.isTransferIn && pairId != null,
            // Only money out can be paid back, whatever the file says; a status this build
            // doesn't know is dropped rather than stored.
            reimbursementStatus = Reimbursements.parse(it.reimbursementStatus)?.takeIf { Reimbursements.canCarry(type.name) },
            ruleLocalTimestamp = it.ruleLocalTimestamp?.let { value ->
                requireNotNull(RuleCalendarTime.parse(value)) { "Invalid transaction rule date or time." }.encode()
            }
        )
    },
    // Trimmed as replaceSplits stores them, so a part still matches its budget line by name.
    transactionSplits = transactions.map { tx ->
        tx.splits.map { SharedTransactionSplitEntity(transactionId = 0, category = it.category.trim(), amountMinor = it.amountMinor, createdAtEpochMillis = nowEpochMillis) }
    },
    // Normalized as a tag edit stores them, each tag once per row.
    transactionTags = transactions.map { Tags.distinct(it.tags) },
    transactionTrips = transactions.map { it.tripUid },
    trips = trips?.map {
        SharedTripEntity(
            uid = it.uid,
            name = it.name.trim(),
            note = it.note?.trim()?.takeIf { note -> note.isNotEmpty() },
            startEpochMillis = it.startEpochMillis,
            endEpochMillis = it.endEpochMillis,
            createdAtEpochMillis = it.createdAtEpochMillis,
            updatedAtEpochMillis = nowEpochMillis,
            automaticAssignment = it.automaticAssignment
        )
    },
    tripExclusions = trips.orEmpty().filter { it.exclusions.isNotEmpty() }.associate { it.uid to it.exclusions },
    goals = goals?.map { goal ->
        SharedGoalEntity(
            uid = goal.uid,
            name = goal.name.trim(),
            targetMinor = goal.targetMinor,
            currency = goal.currency.trim().uppercase(),
            alreadySavedMinor = goal.alreadySavedMinor,
            dueEpochMillis = goal.dueEpochMillis,
            isArchived = goal.isArchived,
            createdAtEpochMillis = goal.createdAtEpochMillis,
            updatedAtEpochMillis = nowEpochMillis
        ) to goal.contributions.map {
            // goalId is filled in once the goal row exists.
            SharedGoalContributionEntity(
                uid = it.uid,
                goalId = 0,
                amountMinor = it.amountMinor,
                occurredAtEpochMillis = it.occurredAtEpochMillis,
                note = it.note,
                createdAtEpochMillis = nowEpochMillis
            )
        }
    },
    extras = extras?.let {
        SharedBackupExtras(
            subscriptions = it.subscriptions?.map { row ->
                require(row.merchantName.isNotBlank() && row.amountMinor >= 0)
                require(SharedSubscriptionEntity.validDirection(row.direction))
                val cadence = SubscriptionCadence.parse(row.billingCadence)
                require(row.billingCadence == null || cadence != null)
                require(row.billingAnchorDay == null || row.billingAnchorDay in 1..31)
                require(!row.automaticallyMatch || (row.isExpense && cadence != null && row.nextPaymentEpochMillis != null))
                row.copy(id = 0)
            },
            rules = it.rules?.onEach { row -> require(row.id.isNotBlank() && row.name.isNotBlank()) },
            cards = it.cards?.map { row ->
                require(row.bankName.isNotBlank() && row.cardLast4.isNotBlank())
                require(row.hasValidReportedCredit())
                val reported = row.reportedCredit?.takeIf { credit -> credit.reportedAtEpochMillis <= nowEpochMillis }
                row.copy(
                    id = 0,
                    reportedAvailableCreditMinor = reported?.availableMinor,
                    reportedAvailableCreditAtEpochMillis = reported?.reportedAtEpochMillis
                )
            },
            recurringTemplates = it.recurringTemplates?.onEach { row -> require(row.valid()) },
            merchantAliases = it.merchantAliases?.map { row ->
                val merchantName = row.merchantName.trim()
                val alias = requireNotNull(MerchantAliasNames.validatedAlias(row.alias))
                require(merchantName.isNotBlank())
                row.copy(merchantKey = MerchantAliasNames.key(merchantName), merchantName = merchantName, alias = alias)
            },
            billShares = it.billShares,
            accountCaptureAliases = it.accountCaptureAliases,
            cardStatementPayments = it.cardStatementPayments,
            merchantMappings = it.merchantMappings?.also {
                require(hasValidMerchantMappings()) { "This backup has invalid saved merchant categories." }
            },
            manualExchangeRates = it.manualExchangeRates?.also { rates ->
                require(rates.validManualRates()) { "This backup has invalid manual exchange rates." }
            }
        )
    },
    goalSourcePositions = goals.orEmpty().flatMap { it.contributions }
        .mapNotNull { row -> row.sourceTransactionIndex?.let { row.uid to it } }.toMap(),
    loanSourcePositions = loans.orEmpty().flatMap { it.payments }
        .mapNotNull { row -> row.sourceTransactionIndex?.let { row.uid to it } }.toMap(),
    loans = loans?.map { loan ->
        SharedLoanEntity(
            uid = loan.uid,
            personName = loan.personName.trim(),
            direction = loan.direction,
            amountMinor = loan.amountMinor,
            currency = loan.currency.trim().uppercase(),
            note = loan.note,
            occurredAtEpochMillis = loan.occurredAtEpochMillis,
            createdAtEpochMillis = loan.createdAtEpochMillis,
            updatedAtEpochMillis = nowEpochMillis,
            isArchived = loan.isArchived
        ) to loan.payments.map {
            // loanId is filled in once the loan row exists.
            SharedLoanPaymentEntity(
                uid = it.uid,
                loanId = 0,
                amountMinor = it.amountMinor,
                occurredAtEpochMillis = it.occurredAtEpochMillis,
                note = it.note,
                createdAtEpochMillis = nowEpochMillis
            )
        }
    }
)

internal fun SharedBackupTables.toSnapshot(): SharedBackupSnapshot =
    snapshotWithPositions(transactions.mapIndexed { position, row -> row.id to position }.toMap())

private fun SharedBackupTables.snapshotWithPositions(positions: Map<Long, Int>): SharedBackupSnapshot = SharedBackupSnapshot(
    categories = backedUpCategories(),
    accounts = accounts.map {
        SharedBackupAccount(
            bankName = it.bankName,
            accountLast4 = it.accountLast4,
            balanceMinor = it.balanceMinor,
            currency = it.currency,
            accountType = it.accountType,
            isCreditCard = it.isCreditCard,
            updatedAtEpochMillis = it.timestampEpochMillis,
            openingBalanceMinor = it.openingBalanceMinor,
            lowBalanceThresholdMinor = it.lowBalanceThresholdMinor
        )
    },
    budgets = budgets.map { (budget, limits) ->
        SharedBackupBudget(
            name = budget.name,
            limitMinor = budget.limitMinor,
            periodType = budget.periodType,
            groupType = budget.groupType,
            currency = budget.currency,
            isActive = budget.isActive,
            startEpochMillis = budget.startEpochMillis,
            endEpochMillis = budget.endEpochMillis,
            categoryLimits = limits.map { SharedBackupBudgetCategory(it.categoryName, it.budgetAmountMinor, it.matchType.ifEmpty { null }) },
            repeatAnchor = budget.repeatAnchor,
            rolloverSinceEpochMillis = budget.rolloverSinceEpochMillis,
            weekendRegion = budget.weekendRegion
        )
    },
    transactions = transactions.mapIndexed { index, it ->
        SharedBackupTransaction(
            merchantName = it.merchantName,
            category = it.category,
            amountMinor = it.amountMinor,
            currency = it.currency,
            transactionType = it.transactionType,
            occurredAtEpochMillis = it.occurredAtEpochMillis,
            note = it.note,
            bankName = it.bankName,
            accountLast4 = it.accountLast4,
            transactionHash = it.transactionHash,
            reference = it.reference,
            balanceAfterMinor = it.balanceAfterMinor,
            isRefund = it.isRefund,
            excludedFromAnalytics = it.excludedFromAnalytics,
            transferPairId = it.transferPairId,
            isTransferIn = it.isTransferIn,
            splits = transactionSplits.getOrNull(index).orEmpty().map { part -> SharedTransactionSplit(part.category, part.amountMinor) },
            tags = transactionTags.getOrNull(index).orEmpty(),
            tripUid = transactionTrips.getOrNull(index),
            reimbursementStatus = it.reimbursementStatus,
            ruleLocalTimestamp = it.ruleLocalTimestamp
        )
    },
    goals = goals?.map { (goal, contributions) ->
        SharedBackupGoal(
            uid = goal.uid,
            name = goal.name,
            targetMinor = goal.targetMinor,
            currency = goal.currency,
            alreadySavedMinor = goal.alreadySavedMinor,
            dueEpochMillis = goal.dueEpochMillis,
            isArchived = goal.isArchived,
            createdAtEpochMillis = goal.createdAtEpochMillis,
            contributions = contributions.map {
                SharedBackupGoalContribution(it.uid, it.amountMinor, it.occurredAtEpochMillis, it.note, positions[it.transactionId])
            }
        )
    },
    loans = loans?.map { (loan, payments) ->
        SharedBackupLoan(
            uid = loan.uid,
            personName = loan.personName,
            direction = loan.direction,
            amountMinor = loan.amountMinor,
            currency = loan.currency,
            note = loan.note,
            occurredAtEpochMillis = loan.occurredAtEpochMillis,
            createdAtEpochMillis = loan.createdAtEpochMillis,
            isArchived = loan.isArchived,
            payments = payments.map {
                SharedBackupLoanPayment(it.uid, it.amountMinor, it.occurredAtEpochMillis, it.note, positions[it.transactionId])
            }
        )
    },
    trips = trips?.map {
        SharedBackupTrip(
            it.uid, it.name, it.note, it.startEpochMillis, it.endEpochMillis, it.createdAtEpochMillis,
            it.automaticAssignment, tripExclusions[it.uid].orEmpty()
        )
    },
    extras = extras?.let { stored ->
        stored.copy(
            subscriptions = stored.subscriptions?.map { it.copy(id = 0) },
            cards = stored.cards?.map { it.copy(id = 0) }
        )
    }
)

private fun SharedBackupTables.backedUpCategories(): List<SharedBackupCategory> {
    val names = categories.associate { it.id to it.name }
    return categories.map { category ->
        val parent = category.parentId?.let(names::get) ?: categoryParents[category.name]
        SharedBackupCategory(category.name, category.colorHex, category.isIncome, category.isSystem, category.displayOrder, parent)
    }
}
