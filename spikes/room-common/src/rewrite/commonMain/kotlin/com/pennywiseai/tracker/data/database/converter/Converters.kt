package com.pennywiseai.tracker.data.database.converter

import androidx.room3.ColumnTypeConverter
import com.pennywiseai.spike.compat.Decimal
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
import com.pennywiseai.tracker.data.webhook.WebhookSyncReason
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/**
 * The app's Converters on common types (M3.1's job, sketched): the same stored TEXT, but the
 * java.time formatters are gone. ISO_LOCAL_DATE_TIME always writes seconds and trims the
 * fraction to its last non-zero digit; kotlinx's toString() drops ":00" seconds and pads the
 * fraction to 3/6/9 digits, so it can't be used as is. Reads keep the fast path plus a
 * kotlinx fallback; the app's yyyy-MM-dd HH:mm:ss formatter fallback has no twin here yet.
 */
class Converters {
    @ColumnTypeConverter
    fun fromBigDecimal(value: Decimal?): String? = value?.toString()

    @ColumnTypeConverter
    fun toBigDecimal(value: String?): Decimal? = value?.let { Decimal(it) }

    @ColumnTypeConverter
    fun fromLocalDateTime(value: LocalDateTime?): String? = value?.let(::isoLocalDateTime)

    @ColumnTypeConverter
    fun toLocalDateTime(value: String?): LocalDateTime? = value?.let { parseStoredDateTime(it) ?: LocalDateTime.parse(it) }

    @ColumnTypeConverter
    fun fromLocalDate(value: LocalDate?): String? = value?.toString()

    @ColumnTypeConverter
    fun toLocalDate(value: String?): LocalDate? {
        if (value == null || value == "0000-00-00" || value.isBlank()) return null
        return runCatching { LocalDate.parse(value) }.getOrNull()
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

/** DateTimeFormatter.ISO_LOCAL_DATE_TIME's output for years 0..9999. */
internal fun isoLocalDateTime(value: LocalDateTime): String = buildString {
    append(value.date.toString())
    append('T')
    append(value.hour.toString().padStart(2, '0')).append(':')
    append(value.minute.toString().padStart(2, '0')).append(':')
    append(value.second.toString().padStart(2, '0'))
    if (value.nanosecond > 0) append('.').append(value.nanosecond.toString().padStart(9, '0').trimEnd('0'))
}

internal fun parseStoredDateTime(text: String): LocalDateTime? {
    val length = text.length
    if (length < 16 || text[4] != '-' || text[7] != '-' || text[13] != ':') return null
    val spaced = when (text[10]) {
        'T' -> false
        ' ' -> true
        else -> return null
    }
    val year = digits(text, 0, 4)
    val month = digits(text, 5, 2)
    val day = digits(text, 8, 2)
    val hour = digits(text, 11, 2)
    val minute = digits(text, 14, 2)
    if (year < 0 || month < 0 || day < 0 || hour < 0 || minute < 0) return null
    // The spaced pattern's yyyy is year-of-era, which has no year 0.
    if (spaced && year == 0) return null
    var second = 0
    var nano = 0
    if (length == 16) {
        // The spaced pattern requires seconds.
        if (spaced) return null
    } else {
        if (length < 19 || text[16] != ':') return null
        second = digits(text, 17, 2)
        if (second < 0) return null
        if (length > 19) {
            // A fraction of 1 to 9 digits, only in the ISO form.
            if (spaced || text[19] != '.' || length == 20 || length > 29) return null
            val fraction = digits(text, 20, length - 20)
            if (fraction < 0) return null
            nano = fraction * POWERS_OF_TEN[29 - length]
        }
    }
    return try {
        LocalDateTime(year, month, day, hour, minute, second, nano)
    } catch (e: IllegalArgumentException) {
        null
    }
}

private val POWERS_OF_TEN = IntArray(9) { var p = 1; repeat(it) { p *= 10 }; p }

/** The [count] ASCII digits at [start] as a number, or -1 if any isn't a digit. */
private fun digits(text: String, start: Int, count: Int): Int {
    var value = 0
    for (i in start until start + count) {
        val digit = text[i] - '0'
        if (digit !in 0..9) return -1
        value = value * 10 + digit
    }
    return value
}
