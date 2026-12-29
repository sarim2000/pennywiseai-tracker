package com.pennywiseai.core.decimal.jvmoracle

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

// The app's JVM code the golden stored-formats.tsv is written from, copied verbatim: the
// java.time Converters the app had before they used StoredDates (amount and date converters,
// parseStoredDateTime; Room annotations and the log line dropped), and
// app/.../data/backup/BackupSerializers.kt. :core:decimal can't depend on :app. Keep the
// Converters copy as it is: it is what already stored rows were written with.

class Converters {
    // Handle both ISO format (2025-08-01T18:17:16) and space format (2025-08-01 18:17:16)
    private val dateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE_TIME
    private val dateTimeFormatterWithSpace = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val dateFormatter = DateTimeFormatter.ISO_LOCAL_DATE

    fun fromBigDecimal(value: BigDecimal?): String? {
        return value?.toString()
    }

    fun toBigDecimal(value: String?): BigDecimal? {
        return value?.let { BigDecimal(it) }
    }

    fun fromLocalDateTime(value: LocalDateTime?): String? {
        return value?.format(dateTimeFormatter)
    }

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

    fun fromLocalDate(value: LocalDate?): String? {
        return value?.format(dateFormatter)
    }

    fun toLocalDate(value: String?): LocalDate? {
        return value?.let { dateString ->
            // Handle invalid dates
            if (dateString == "0000-00-00" || dateString.isBlank()) {
                return null
            }
            try {
                LocalDate.parse(dateString, dateFormatter)
            } catch (e: Exception) {
                null
            }
        }
    }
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

object BigDecimalSerializer : KSerializer<BigDecimal> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("java.math.BigDecimal", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: BigDecimal) {
        encoder.encodeString(value.toPlainString())
    }

    override fun deserialize(decoder: Decoder): BigDecimal =
        BigDecimal(decoder.decodeString())
}

object LocalDateTimeSerializer : KSerializer<LocalDateTime> {
    private val formatter = DateTimeFormatter.ISO_LOCAL_DATE_TIME

    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("java.time.LocalDateTime", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: LocalDateTime) {
        encoder.encodeString(value.format(formatter))
    }

    override fun deserialize(decoder: Decoder): LocalDateTime =
        LocalDateTime.parse(decoder.decodeString(), formatter)
}

object LocalDateSerializer : KSerializer<LocalDate> {
    private val formatter = DateTimeFormatter.ISO_LOCAL_DATE

    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("java.time.LocalDate", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: LocalDate) {
        encoder.encodeString(value.format(formatter))
    }

    override fun deserialize(decoder: Decoder): LocalDate =
        LocalDate.parse(decoder.decodeString(), formatter)
}

val backupSerializersModule: SerializersModule = SerializersModule {
    contextual(BigDecimal::class, BigDecimalSerializer)
    contextual(LocalDateTime::class, LocalDateTimeSerializer)
    contextual(LocalDate::class, LocalDateSerializer)
}

val backupJson: Json = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    encodeDefaults = true
    isLenient = true
    serializersModule = backupSerializersModule
}
