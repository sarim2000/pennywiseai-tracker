package com.pennywiseai.shared.data.statement

import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.domain.rules.SharedRuleApplicationDraft

class SharedStatementPreview internal constructor(
    val rows: List<SharedStatementPreviewRow>,
    val issue: String? = null,
    val invalidRows: Int = 0
)

class SharedStatementPreviewRow internal constructor(
    val index: Int,
    internal val candidate: SharedStatementCandidate,
    val isDuplicate: Boolean,
    val isPossibleDuplicate: Boolean,
    val sourceRow: Int?
) {
    val merchantName: String get() = candidate.transaction.merchantName
    val category: String get() = candidate.transaction.category
    val transactionType: String get() = candidate.transaction.transactionType.name
    val currency: String get() = candidate.transaction.currency
    val amountMinor: Long get() = candidate.transaction.amountMinor
    val occurredAtEpochMillis: Long get() = candidate.transaction.occurredAtEpochMillis
    val bankName: String? get() = candidate.transaction.bankName
    val balanceAfterMinor: Long? get() = candidate.transaction.balanceAfterMinor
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
    internal val recordedTimestamp: Long
)

internal data class SharedStatementCandidate(
    val transaction: SharedTransaction,
    val legacyHash: String?,
    val parsedType: String,
    val trustedReference: String?,
    val application: SharedRuleApplicationDraft? = null
) {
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

sealed class SharedStatementImportResult {
    data class Success(
        val imported: Int,
        val skippedDuplicates: Int,
        val totalParsed: Int
    ) : SharedStatementImportResult()

    data class Error(val message: String) : SharedStatementImportResult()
}
