package com.pennywiseai.shared.data.local.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey
import com.pennywiseai.shared.domain.cards.CardStatementSettings
import com.pennywiseai.shared.domain.cards.ReportedCardCredit

@Entity(
    tableName = "shared_cards",
    indices = [Index(value = ["bank_name", "card_last4"], unique = true)]
)
data class SharedCardEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    @ColumnInfo(name = "card_last4")
    val cardLast4: String,
    @ColumnInfo(name = "card_type")
    val cardType: String = "CREDIT",
    @ColumnInfo(name = "bank_name")
    val bankName: String,
    @ColumnInfo(name = "account_last4")
    val accountLast4: String? = null,
    @ColumnInfo(name = "is_active")
    val isActive: Boolean = true,
    @ColumnInfo(name = "last_balance_minor")
    val lastBalanceMinor: Long? = null,
    @ColumnInfo(name = "currency")
    val currency: String = "INR",
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
    @ColumnInfo(name = "credit_limit_minor", defaultValue = "NULL")
    val creditLimitMinor: Long? = null,
    @ColumnInfo(name = "statement_day", defaultValue = "NULL")
    val statementDay: Int? = null,
    @ColumnInfo(name = "due_day", defaultValue = "NULL")
    val dueDay: Int? = null,
    @ColumnInfo(name = "statement_date_epoch_millis", defaultValue = "NULL")
    val statementDateEpochMillis: Long? = null,
    @ColumnInfo(name = "statement_amount_minor", defaultValue = "NULL")
    val statementAmountMinor: Long? = null,
    @ColumnInfo(name = "reported_available_credit_minor", defaultValue = "NULL")
    val reportedAvailableCreditMinor: Long? = null,
    @ColumnInfo(name = "reported_available_credit_at_epoch_millis", defaultValue = "NULL")
    val reportedAvailableCreditAtEpochMillis: Long? = null
) {
    val statementSettings: CardStatementSettings
        get() = CardStatementSettings(creditLimitMinor, statementDay, dueDay, statementDateEpochMillis, statementAmountMinor)

    val reportedCredit: ReportedCardCredit?
        get() {
            val amount = reportedAvailableCreditMinor ?: return null
            val date = reportedAvailableCreditAtEpochMillis ?: return null
            if (cardType != "CREDIT" || amount < 0 || date <= 0 ||
                !cardLast4.matches(Regex("[0-9]{4}")) || !currency.matches(Regex("[A-Za-z]{3}"))
            ) return null
            return ReportedCardCredit(bankName, cardLast4, currency, amount, date)
        }

    internal fun hasValidReportedCredit(): Boolean =
        (reportedAvailableCreditMinor == null && reportedAvailableCreditAtEpochMillis == null) || reportedCredit != null

    internal fun withStatementSettings(settings: CardStatementSettings): SharedCardEntity = copy(
        creditLimitMinor = settings.creditLimitMinor,
        statementDay = settings.statementDay,
        dueDay = settings.dueDay,
        statementDateEpochMillis = settings.statementDateEpochMillis,
        statementAmountMinor = settings.statementAmountMinor
    )
}
