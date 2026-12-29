package com.pennywiseai.tracker.data.database.entity

import androidx.room3.Embedded
import androidx.room3.Relation
import com.pennywiseai.core.decimal.Decimal
import com.pennywiseai.core.decimal.Decimals
import com.pennywiseai.core.decimal.plus

/**
 * The category a total files [category] under: a blank one is Others. Budgets and the
 * Transactions list's category filter both match through this, so a budget's Others line
 * opens a list that holds the rows it counted.
 */
fun countedCategory(category: String): String = category.ifEmpty { "Others" }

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
     */
    fun getAmountByCategory(): Map<String, Decimal> {
        return if (hasSplits) {
            // Group by category and sum amounts (in case of duplicates)
            splits.groupBy { it.category }
                .mapValues { (_, splitList) -> splitList.fold(Decimals.ZERO) { acc, split -> acc + split.amount } }
        } else {
            mapOf(transaction.category to transaction.amount)
        }
    }

    /**
     * Calculates total of all splits. Should equal transaction.amount when valid.
     */
    fun getSplitsTotal(): Decimal {
        return splits.fold(Decimals.ZERO) { acc, split -> acc + split.amount }
    }
}
