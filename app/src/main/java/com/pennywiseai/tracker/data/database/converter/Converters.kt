package com.pennywiseai.tracker.data.database.converter

import androidx.room3.ColumnTypeConverter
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
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

class Converters {
    // Handle both ISO format (2025-08-01T18:17:16) and space format (2025-08-01 18:17:16)
    private val dateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE_TIME
    private val dateTimeFormatterWithSpace = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val dateFormatter = DateTimeFormatter.ISO_LOCAL_DATE

    @ColumnTypeConverter
    fun fromBigDecimal(value: BigDecimal?): String? {
        return value?.toString()
    }

    @ColumnTypeConverter
    fun toBigDecimal(value: String?): BigDecimal? {
        return value?.let { BigDecimal(it) }
    }

    @ColumnTypeConverter
    fun fromLocalDateTime(value: LocalDateTime?): String? {
        return value?.format(dateTimeFormatter)
    }

    @ColumnTypeConverter
    fun toLocalDateTime(value: String?): LocalDateTime? {
        return value?.let { dateStr ->
            parseStoredDateTime(dateStr) ?: try {
                // Try ISO format first (with 'T')
                LocalDateTime.parse(dateStr, dateTimeFormatter)
            } catch (e: Exception) {
                // Fall back to space format
                LocalDateTime.parse(dateStr, dateTimeFormatterWithSpace)
            }
        }
    }

    // A JSON array: a bank's name can hold a comma or an underscore.
    @ColumnTypeConverter
    fun fromStringSet(value: Set<String>?): String? = value?.let { Json.encodeToString(it) }

    @ColumnTypeConverter
    fun toStringSet(value: String?): Set<String>? = value?.let { Json.decodeFromString<Set<String>>(it) }

    @ColumnTypeConverter
    fun fromLocalDate(value: LocalDate?): String? {
        return value?.format(dateFormatter)
    }

    @ColumnTypeConverter
    fun toLocalDate(value: String?): LocalDate? {
        return value?.let { dateString ->
            // Handle invalid dates
            if (dateString == "0000-00-00" || dateString.isBlank()) {
                return null
            }
            try {
                LocalDate.parse(dateString, dateFormatter)
            } catch (e: Exception) {
                android.util.Log.w("Converters", "Invalid date format: $dateString", e)
                null
            }
        }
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

/**
 * The stored shapes, "2025-08-01T18:17", "2025-08-01T18:17:16", "2025-08-01T18:17:16.123"
 * and "2025-08-01 18:17:16", read without [DateTimeFormatter]. Room reads three of these per
 * transaction row, and the formatter's parse context and field resolution made them the
 * largest cost of loading a ledger. Null for any other shape or an out-of-range field, which
 * the formatters then parse, adjust or reject exactly as before.
 */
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
        LocalDateTime.of(year, month, day, hour, minute, second, nano)
    } catch (e: java.time.DateTimeException) {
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
