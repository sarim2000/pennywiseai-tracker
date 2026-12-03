package com.pennywiseai.shared.domain.money

import com.pennywiseai.shared.domain.loans.Loans

/** The direction and purpose of a share allocated from an existing ledger row. */
enum class LinkedMovementKind { GOAL, REPAYMENT_RECEIVED, REPAYMENT_SENT }

class LinkedSourceChangeException :
    IllegalArgumentException("This edit conflicts with the transaction’s goal contributions, loan repayments, or bill shares.")

object LinkedMovements {
    fun loanRepaymentKind(direction: String): LinkedMovementKind =
        if (direction == Loans.LENT) LinkedMovementKind.REPAYMENT_RECEIVED else LinkedMovementKind.REPAYMENT_SENT

    /** A refund or transfer cannot be used as a new deposit or repayment. */
    fun eligible(
        kind: LinkedMovementKind,
        transactionType: String,
        isRefund: Boolean,
        sourceCurrency: String,
        targetCurrency: String
    ): Boolean {
        if (isRefund || !sourceCurrency.equals(targetCurrency, ignoreCase = true)) return false
        return when (kind) {
            LinkedMovementKind.GOAL -> transactionType == "EXPENSE" || transactionType == "INCOME"
            LinkedMovementKind.REPAYMENT_RECEIVED -> transactionType == "INCOME"
            LinkedMovementKind.REPAYMENT_SENT -> transactionType == "EXPENSE"
        }
    }

    /** Goal and loan allocations use the same pool, with no sums that could wrap. */
    fun availableMinor(sourceMinor: Long, allocatedMinor: List<Long>): Long {
        var remaining = sourceMinor.coerceAtLeast(0)
        for (part in allocatedMinor) {
            if (part <= 0 || part >= remaining) return 0
            remaining -= part
        }
        return remaining
    }

    /** Existing movements keep their original amount. An incompatible edit can be made after unlinking them. */
    fun canKeepSource(
        beforeType: String,
        afterType: String,
        beforeCurrency: String,
        afterCurrency: String,
        afterAmountMinor: Long,
        afterIsRefund: Boolean,
        allocatedMinor: List<Long>
    ): Boolean {
        if (allocatedMinor.isEmpty()) return true
        if (afterIsRefund || afterType != beforeType || !beforeCurrency.equals(afterCurrency, ignoreCase = true)) return false
        var remaining = afterAmountMinor
        for (part in allocatedMinor) {
            if (part <= 0 || part > remaining) return false
            remaining -= part
        }
        return true
    }
}
