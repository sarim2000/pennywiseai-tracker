package com.pennywiseai.tracker.data.database.entity

import androidx.room3.Embedded
import androidx.room3.Relation
import com.pennywiseai.tracker.data.repository.LinkedTransactionSummary
import java.math.BigDecimal

data class TransactionWithSplits(
    @Embedded
    val transaction: TransactionEntity,

    @Relation(
        parentColumns = ["id"],
        entityColumns = ["transaction_id"]
    )
    val splits: List<TransactionSplitEntity>
) {
    val hasSplits: Boolean
        get() = splits.isNotEmpty()

    /**
     * Returns amount breakdown by category.
     * If transaction has splits, returns split amounts.
     * Otherwise, returns the full transaction amount under its category.
     * If [linkedSummary] is provided, adjusts the effective amount according to links.
     */
    fun getAmountByCategory(linkedSummary: LinkedTransactionSummary? = null): Map<String, BigDecimal> {
        val effectiveAmount = if (linkedSummary != null) {
            when (transaction.transactionType) {
                TransactionType.INCOME -> linkedSummary.netIncome(transaction.amount)
                TransactionType.EXPENSE, TransactionType.CREDIT ->
                    linkedSummary.netExpense(transaction.amount).coerceAtLeast(BigDecimal.ZERO)
                else -> transaction.amount
            }
        } else {
            transaction.amount
        }

        return if (hasSplits) {
            val totalSplits = getSplitsTotal()
            // Group by category and sum amounts (in case of duplicates)
            splits.groupBy { it.category }
                .mapValues { (_, splitList) ->
                    val rawSplitSum = splitList.fold(BigDecimal.ZERO) { acc, split -> acc + split.amount }
                    if (linkedSummary != null && totalSplits > BigDecimal.ZERO) {
                        rawSplitSum.multiply(effectiveAmount).divide(totalSplits, 4, java.math.RoundingMode.HALF_UP)
                    } else {
                        rawSplitSum
                    }
                }
        } else {
            mapOf(transaction.category to effectiveAmount)
        }
    }

    /**
     * Calculates total of all splits. Should equal transaction.amount when valid.
     */
    fun getSplitsTotal(): BigDecimal {
        return splits.fold(BigDecimal.ZERO) { acc, split -> acc + split.amount }
    }

    /**
     * Checks if splits are valid (sum equals transaction amount within tolerance).
     */
    fun areSplitsValid(tolerance: BigDecimal = BigDecimal("0.01")): Boolean {
        if (!hasSplits) return true
        val difference = (transaction.amount - getSplitsTotal()).abs()
        return difference <= tolerance
    }
}
