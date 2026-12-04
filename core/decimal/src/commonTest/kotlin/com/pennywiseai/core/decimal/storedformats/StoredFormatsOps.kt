package com.pennywiseai.core.decimal.storedformats

import com.pennywiseai.core.decimal.Decimal
import com.pennywiseai.core.decimal.GoldenRow
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.number
import kotlinx.serialization.ContextualSerializer
import kotlinx.serialization.builtins.ListSerializer

/**
 * What stored-formats.tsv pins: the bytes the common [Converters] and backup serializers
 * write and the values they read. StoredFormatsGoldenGenerator answers the same ops with the
 * app's JVM code.
 */
object StoredFormatsOps {
    private val converters = Converters()

    fun evaluate(row: GoldenRow): String = attempt {
        val a = row.args
        when (row.op) {
            "db.decimal" -> converters.fromBigDecimal(converters.toBigDecimal(a[0])).toString()
            "db.dateTime.write" -> converters.fromLocalDateTime(dateTime(a)).toString()
            "db.dateTime.read" -> converters.toLocalDateTime(a[0])?.let(::canonical).toString()
            "db.date.write" -> converters.fromLocalDate(date(a)).toString()
            "db.date.read" -> converters.toLocalDate(a[0])?.let(::canonical).toString()
            "json.decimal.write" -> backupJson.encodeToString(BigDecimalSerializer, Decimal(a[0]))
            "json.decimal.read" -> backupJson.decodeFromString(BigDecimalSerializer, a[0]).toString()
            "json.dateTime.write" -> backupJson.encodeToString(LocalDateTimeSerializer, dateTime(a))
            "json.dateTime.read" -> canonical(backupJson.decodeFromString(LocalDateTimeSerializer, a[0]))
            "json.date.write" -> backupJson.encodeToString(LocalDateSerializer, date(a))
            "json.date.read" -> canonical(backupJson.decodeFromString(LocalDateSerializer, a[0]))
            "json.contextual" -> backupJson.encodeToString(
                ListSerializer(ContextualSerializer(Decimal::class)),
                a[0].split(';').map(::Decimal),
            )
            else -> error("unknown op ${row.op}")
        }
    }

    private fun dateTime(a: List<String>): LocalDateTime {
        val n = a.map(String::toInt)
        return LocalDateTime(LocalDate(n[0], n[1], n[2]), LocalTime(n[3], n[4], n[5], n[6]))
    }

    private fun date(a: List<String>): LocalDate = a.map(String::toInt).let { LocalDate(it[0], it[1], it[2]) }

    private fun canonical(v: LocalDateTime) =
        canonicalDateTime(v.year, v.month.number, v.day, v.hour, v.minute, v.second, v.nanosecond)

    private fun canonical(v: LocalDate) = canonicalDate(v.year, v.month.number, v.day)
}

/** A read date-time as its fields, the same on every platform. */
fun canonicalDateTime(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int, nano: Int): String =
    listOf(year, month, day, hour, minute, second, nano).joinToString("|")

fun canonicalDate(year: Int, month: Int, day: Int): String = listOf(year, month, day).joinToString("|")

/** Any exception is "THROW": java.time and the port fail with different types. */
fun attempt(block: () -> String): String = try {
    block()
} catch (e: Exception) {
    "THROW"
}
