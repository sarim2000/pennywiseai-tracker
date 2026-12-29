package com.pennywiseai.tracker.data.database.converter

import androidx.room3.ColumnTypeConverter
import com.pennywiseai.core.dates.LocalDate
import com.pennywiseai.core.dates.LocalDateTime
import com.pennywiseai.core.dates.StoredDates
import com.pennywiseai.core.decimal.Decimal
import com.pennywiseai.tracker.data.database.entity.BudgetGroupType
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.BudgetPeriodType
import com.pennywiseai.tracker.data.database.entity.LoanDirection
import com.pennywiseai.tracker.data.database.entity.LoanStatus
import com.pennywiseai.tracker.data.database.entity.ReimbursementStatus
import com.pennywiseai.tracker.data.database.entity.SubscriptionDirection
import com.pennywiseai.tracker.data.database.entity.SubscriptionState
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.WebhookDataType
import com.pennywiseai.tracker.data.database.entity.WebhookLogStatus
import com.pennywiseai.tracker.data.database.entity.WebhookRangePreset
import com.pennywiseai.tracker.data.database.entity.WebhookSyncReason
import kotlinx.serialization.json.Json

/** Amounts and dates as text: docs/stored-formats.md. */
class Converters {
    @ColumnTypeConverter
    fun fromDecimal(value: Decimal?): String? {
        return value?.toString()
    }

    @ColumnTypeConverter
    fun toDecimal(value: String?): Decimal? {
        return value?.let { Decimal(it) }
    }

    @ColumnTypeConverter
    fun fromLocalDateTime(value: LocalDateTime?): String? {
        return value?.let(StoredDates::write)
    }

    @ColumnTypeConverter
    fun toLocalDateTime(value: String?): LocalDateTime? {
        return value?.let(StoredDates::readDateTime)
    }

    // A JSON array: a bank's name can hold a comma or an underscore.
    @ColumnTypeConverter
    fun fromStringSet(value: Set<String>?): String? = value?.let { Json.encodeToString(it) }

    @ColumnTypeConverter
    fun toStringSet(value: String?): Set<String>? = value?.let { Json.decodeFromString<Set<String>>(it) }

    @ColumnTypeConverter
    fun fromLocalDate(value: LocalDate?): String? {
        return value?.let(StoredDates::write)
    }

    @ColumnTypeConverter
    fun toLocalDate(value: String?): LocalDate? {
        return value?.let(StoredDates::readDateOrNull)
    }

    @ColumnTypeConverter
    fun fromTransactionType(value: TransactionType): String {
        return value.name
    }

    @ColumnTypeConverter
    fun toTransactionType(value: String): TransactionType {
        return TransactionType.valueOf(value)
    }

    @ColumnTypeConverter
    fun fromSubscriptionState(value: SubscriptionState): String {
        return value.name
    }

    @ColumnTypeConverter
    fun toSubscriptionState(value: String): SubscriptionState {
        return SubscriptionState.valueOf(value)
    }

    @ColumnTypeConverter
    fun fromSubscriptionDirection(value: SubscriptionDirection): String {
        return value.name
    }

    @ColumnTypeConverter
    fun toSubscriptionDirection(value: String): SubscriptionDirection {
        return SubscriptionDirection.valueOf(value)
    }

    @ColumnTypeConverter
    fun fromBudgetPeriodType(value: BudgetPeriodType): String {
        return value.name
    }

    @ColumnTypeConverter
    fun toBudgetPeriodType(value: String): BudgetPeriodType {
        return BudgetPeriodType.valueOf(value)
    }

    @ColumnTypeConverter
    fun fromBudgetGroupType(value: BudgetGroupType): String {
        return value.name
    }

    @ColumnTypeConverter
    fun toBudgetGroupType(value: String): BudgetGroupType {
        return BudgetGroupType.valueOf(value)
    }

    @ColumnTypeConverter
    fun fromBudgetImpactType(value: BudgetImpactType?): String? {
        return value?.name
    }

    @ColumnTypeConverter
    fun toBudgetImpactType(value: String?): BudgetImpactType? {
        return value?.let { BudgetImpactType.valueOf(it) }
    }

    @ColumnTypeConverter
    fun fromReimbursementStatus(value: ReimbursementStatus?): String? = value?.name

    @ColumnTypeConverter
    fun toReimbursementStatus(value: String?): ReimbursementStatus? = value?.let { ReimbursementStatus.valueOf(it) }

    @ColumnTypeConverter
    fun fromLoanDirection(value: LoanDirection): String {
        return value.name
    }

    @ColumnTypeConverter
    fun toLoanDirection(value: String): LoanDirection {
        return LoanDirection.valueOf(value)
    }

    @ColumnTypeConverter
    fun fromLoanStatus(value: LoanStatus): String {
        return value.name
    }

    @ColumnTypeConverter
    fun toLoanStatus(value: String): LoanStatus {
        return LoanStatus.valueOf(value)
    }

    @ColumnTypeConverter fun fromWebhookDataType(value: WebhookDataType): String = value.name
    @ColumnTypeConverter fun toWebhookDataType(value: String): WebhookDataType = WebhookDataType.valueOf(value)
    @ColumnTypeConverter fun fromWebhookLogStatus(value: WebhookLogStatus): String = value.name
    @ColumnTypeConverter fun toWebhookLogStatus(value: String): WebhookLogStatus = WebhookLogStatus.valueOf(value)
    @ColumnTypeConverter fun fromWebhookRangePreset(value: WebhookRangePreset): String = value.name
    @ColumnTypeConverter fun toWebhookRangePreset(value: String): WebhookRangePreset = WebhookRangePreset.valueOf(value)
    @ColumnTypeConverter fun fromWebhookSyncReason(value: WebhookSyncReason): String = value.name
    @ColumnTypeConverter fun toWebhookSyncReason(value: String): WebhookSyncReason = WebhookSyncReason.valueOf(value)
}
