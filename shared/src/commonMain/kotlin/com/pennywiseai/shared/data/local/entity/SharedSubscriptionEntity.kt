package com.pennywiseai.shared.data.local.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.PrimaryKey

@Entity(tableName = "shared_subscriptions")
data class SharedSubscriptionEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    @ColumnInfo(name = "merchant_name")
    val merchantName: String,
    @ColumnInfo(name = "amount_minor")
    val amountMinor: Long,
    @ColumnInfo(name = "next_payment_epoch_millis")
    val nextPaymentEpochMillis: Long? = null,
    @ColumnInfo(name = "state")
    val state: String = "ACTIVE",
    @ColumnInfo(name = "bank_name")
    val bankName: String? = null,
    @ColumnInfo(name = "umn")
    val umn: String? = null,
    @ColumnInfo(name = "category")
    val category: String? = null,
    @ColumnInfo(name = "currency")
    val currency: String = "INR",
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
    @ColumnInfo(name = "billing_cadence", defaultValue = "NULL")
    val billingCadence: String? = null,
    @ColumnInfo(name = "billing_anchor_day", defaultValue = "NULL")
    val billingAnchorDay: Int? = null,
    @ColumnInfo(name = "automatically_match", defaultValue = "0")
    val automaticallyMatch: Boolean = false,
    @ColumnInfo(name = "last_paid_at_epoch_millis", defaultValue = "NULL")
    val lastPaidAtEpochMillis: Long? = null,
    @ColumnInfo(name = "account_last4", defaultValue = "NULL")
    val accountLast4: String? = null,
    @ColumnInfo(name = "direction", defaultValue = "'EXPENSE'")
    val direction: String = "EXPENSE"
) {
    internal val isExpense: Boolean get() = direction == "EXPENSE"

    internal companion object {
        fun validDirection(value: String): Boolean = value == "EXPENSE" || value == "INCOME"
    }
}
