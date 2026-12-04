package com.pennywiseai.shared.data.statement

import com.pennywiseai.shared.data.local.entity.SharedRuleEntity
import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.model.SharedTransactionType
import com.pennywiseai.shared.domain.rules.RuleAccountIdentity
import com.pennywiseai.shared.domain.rules.RuleTextEvidence
import com.pennywiseai.shared.domain.rules.SharedRuleApplicationDraft
import com.pennywiseai.shared.domain.rules.SharedRuleEvaluator

class SharedStatementPreview internal constructor(
    val rows: List<SharedStatementPreviewRow>,
    val issue: String? = null,
    val invalidRows: Int = 0
) {
    internal fun withBlockedRows(blocked: Set<SharedStatementCandidate>): SharedStatementPreview =
        SharedStatementPreview(rows.map { row -> if (row.candidate in blocked) row.markBlocked() else row }, issue, invalidRows)
}

class SharedStatementPreviewRow internal constructor(
    val index: Int,
    internal val candidate: SharedStatementCandidate,
    val isDuplicate: Boolean,
    val isPossibleDuplicate: Boolean,
    val sourceRow: Int?
) {
    val isBlocked: Boolean get() = candidate.blockedAtPreview
    val merchantName: String get() = candidate.transaction.merchantName
    val category: String get() = candidate.transaction.category
    val transactionType: String get() = candidate.transaction.transactionType.name
    val currency: String get() = candidate.transaction.currency
    val amountMinor: Long get() = candidate.transaction.amountMinor
    val occurredAtEpochMillis: Long get() = candidate.transaction.occurredAtEpochMillis
    val bankName: String? get() = candidate.transaction.bankName
    val balanceAfterMinor: Long? get() = candidate.transaction.balanceAfterMinor
    val addedTags: List<String> get() = candidate.application?.newTags.orEmpty()

    internal fun markBlocked(): SharedStatementPreviewRow {
        val unadjusted = candidate.transaction.copy(
            category = candidate.ruleSubject.category ?: candidate.transaction.category,
            transactionType = SharedTransactionType.fromStorage(candidate.parsedType)
        )
        return SharedStatementPreviewRow(
            index, candidate.copy(transaction = unadjusted, application = null, blockedAtPreview = true),
            false, false, sourceRow
        )
    }
}

@ConsistentCopyVisibility
data class SharedStatementBalanceCheck internal constructor(
    val bankName: String,
    val accountLast4: String,
    val currency: String,
    val statementTimestamp: Long,
    val statementBalanceMinor: Long,
    val recordedBalanceMinor: Long,
    val canApply: Boolean,
    internal val recordedTimestamp: Long,
    internal val ruleSubject: SharedRuleEvaluator.Subject,
    internal val ruleText: RuleTextEvidence
)

internal data class SharedStatementCandidate(
    val transaction: SharedTransaction,
    val legacyHash: String?,
    val parsedType: String,
    val trustedReference: String?,
    val application: SharedRuleApplicationDraft? = null,
    /** Keep the pre-rule fields so approval never matches on a category or type assigned by a rule. */
    val ruleSubject: SharedRuleEvaluator.Subject = SharedRuleEvaluator.Subject(
        transaction.merchantName, transaction.bankName, transaction.category, parsedType,
        ruleLocalTimestamp = transaction.ruleLocalTimestamp,
        accountKey = RuleAccountIdentity.ledgerKey(transaction.bankName, transaction.accountLast4, transaction.transactionHash)
    ),
    val blockedAtPreview: Boolean = false
) {
    fun isBlockedBy(rules: List<SharedRuleEntity>): Boolean =
        blockedAtPreview || SharedRuleEvaluator.blocksBankCapture(rules, ruleSubject, RuleTextEvidence.localNote(transaction.note))

    // Bank references can repeat across two accounts or opposite directions of one payment.
    fun samePayment(existing: SharedTransaction): Boolean =
        transaction.amountMinor == existing.amountMinor &&
            transaction.currency.equals(existing.currency, ignoreCase = true) &&
            (existing.transactionType.name == parsedType || existing.transactionType == transaction.transactionType) &&
            compatible(transaction.bankName, existing.bankName) &&
            compatible(transaction.accountLast4, existing.accountLast4)

    fun matchesReference(existing: SharedTransaction): Boolean =
        samePayment(existing) && existing.occurredAtEpochMillis in
            (transaction.occurredAtEpochMillis - MATCH_WINDOW)..(transaction.occurredAtEpochMillis + MATCH_WINDOW)

    private fun compatible(first: String?, second: String?): Boolean =
        first.isNullOrBlank() || second.isNullOrBlank() || first.equals(second, ignoreCase = true)

    companion object {
        const val MATCH_WINDOW = 36 * 60 * 60 * 1000L
    }
}

/** The writer saw a new blocking rule and refused the whole selection before any writes. */
internal class StatementRulesChanged(val blocked: Set<SharedStatementCandidate>) : IllegalStateException()

sealed class SharedStatementImportResult {
    data class Success(
        val imported: Int,
        val skippedDuplicates: Int,
        val totalParsed: Int
    ) : SharedStatementImportResult()

    data class RulesChanged(val preview: SharedStatementPreview) : SharedStatementImportResult()

    data class Error(val message: String) : SharedStatementImportResult()
}
