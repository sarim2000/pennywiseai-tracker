package com.pennywiseai.shared.data.local.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.PrimaryKey
import com.pennywiseai.shared.domain.money.RecurringCadence
import kotlinx.datetime.LocalDate

/**
 * Explicit automatic ledger entries for manual bills or income. The next date
 * is ISO yyyy-MM-dd, independent of any recorded transaction's zone or amount.
 */
@Entity(tableName = "shared_recurring_templates")
data class SharedRecurringTemplateEntity(
    @PrimaryKey
    val uid: String = "",
    @ColumnInfo(name = "merchant_name")
    val merchantName: String = "",
    @ColumnInfo(name = "amount_minor")
    val amountMinor: Long = 0,
    val currency: String = "INR",
    val category: String = "Others",
    @ColumnInfo(name = "transaction_type")
    val transactionType: String = "EXPENSE",
    val cadence: String = RecurringCadence.MONTHLY.name,
    @ColumnInfo(name = "day_of_month")
    val dayOfMonth: Int = 1,
    @ColumnInfo(name = "next_due_date")
    val nextDueDate: String = "",
    @ColumnInfo(name = "bank_name")
    val bankName: String? = null,
    @ColumnInfo(name = "account_last4")
    val accountLast4: String? = null,
    val note: String? = null,
    @ColumnInfo(name = "is_active")
    val isActive: Boolean = false,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long = 0
) {
    internal fun valid(): Boolean = uid.isNotBlank() && merchantName.isNotBlank() && amountMinor > 0 &&
        currency.length == 3 && currency.all { it in 'A'..'Z' } &&
        transactionType in setOf("EXPENSE", "INCOME") &&
        RecurringCadence.entries.any { it.name == cadence } &&
        dayOfMonth in 1..31 && canonicalDate(nextDueDate) != null &&
        updatedAtEpochMillis in 0 until Long.MAX_VALUE

    internal companion object {
        fun canonicalDate(value: String): LocalDate? =
            runCatching { LocalDate.parse(value) }.getOrNull()?.takeIf { it.year in 1..9999 && it.toString() == value }
    }
}
