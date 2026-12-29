package com.pennywiseai.core.decimal.jvmoracle

import com.pennywiseai.core.decimal.regenerating
import com.pennywiseai.core.decimal.storedformats.attempt
import com.pennywiseai.core.decimal.storedformats.canonicalDate
import com.pennywiseai.core.decimal.storedformats.canonicalDateTime
import com.pennywiseai.core.decimal.writeGolden
import kotlinx.serialization.ContextualSerializer
import kotlinx.serialization.builtins.ListSerializer
import java.math.BigDecimal
import java.math.BigInteger
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.random.Random
import kotlin.test.Test

/**
 * Writes src/commonTest/golden/stored-formats.tsv from the app's JVM converters and backup
 * serializers (AppConverters.kt): the TEXT and JSON they write for random values, and what
 * they read from every stored shape, the edge cases and thousands of corrupted ones.
 * Off by default; regenerate with
 *   GOLDEN_REGEN=1 ./gradlew :core:decimal:testAndroidHostTest --tests '*StoredFormatsGoldenGenerator*'
 */
class StoredFormatsGoldenGenerator {
    private val random = Random(20261204)
    private val converters = Converters()
    private val rows = mutableListOf<List<String>>()

    private fun row(op: String, vararg args: String, answer: () -> String) {
        rows += listOf(op, *args, attempt(answer))
    }

    @Test
    fun regenerate() {
        if (!regenerating) return

        val decimals = DECIMALS + List(300) { randomDecimal() }
        decimals.forEach { row("db.decimal", it) { converters.fromBigDecimal(converters.toBigDecimal(it)).toString() } }

        val dateTimes = List(2500) { randomDateTime() }
        dateTimes.forEach { v -> row("db.dateTime.write", *fields(v)) { converters.fromLocalDateTime(v).toString() } }

        val spaced = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        val minutes = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")
        val millis = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS")
        val modern = dateTimes.filter { it.year in 1..9999 }
        val stored = modern.take(600).map { converters.fromLocalDateTime(it)!! } +
            modern.drop(600).take(400).map { it.format(spaced) } +
            modern.drop(1000).take(200).map { it.format(minutes) } +
            // DAO SQL writes strftime('%Y-%m-%dT%H:%M:%f', 'now', 'localtime'): seconds and milliseconds.
            modern.drop(1200).take(200).map { it.format(millis) }
        val dateTimeReads = DATE_TIME_EDGES + stored + List(2500) { fuzz(stored.random(random)) }
        dateTimeReads.forEach { text -> row("db.dateTime.read", text) { converters.toLocalDateTime(text)?.let(::canonical).toString() } }

        val dates = List(500) { randomDateTime().toLocalDate() }
        dates.forEach { v -> row("db.date.write", v.year.toString(), v.monthValue.toString(), v.dayOfMonth.toString()) { converters.fromLocalDate(v).toString() } }
        val storedDates = dates.filter { it.year in 1..9999 }.map { converters.fromLocalDate(it)!! }
        (DATE_EDGES + storedDates.take(200) + List(800) { fuzz(storedDates.random(random)) }).forEach { text ->
            row("db.date.read", text) { converters.toLocalDate(text)?.let(::canonical).toString() }
        }

        decimals.forEach { row("json.decimal.write", it) { backupJson.encodeToString(BigDecimalSerializer, BigDecimal(it)) } }
        (JSON_DECIMALS + decimals.take(150).map { "\"$it\"" }).forEach { json ->
            row("json.decimal.read", json) { backupJson.decodeFromString(BigDecimalSerializer, json).toString() }
        }
        dateTimes.take(400).forEach { v -> row("json.dateTime.write", *fields(v)) { backupJson.encodeToString(LocalDateTimeSerializer, v) } }
        (DATE_TIME_EDGES + stored.shuffled(random).take(300)).map { "\"$it\"" }.forEach { json ->
            row("json.dateTime.read", json) { canonical(backupJson.decodeFromString(LocalDateTimeSerializer, json)) }
        }
        dates.take(150).forEach { v -> row("json.date.write", v.year.toString(), v.monthValue.toString(), v.dayOfMonth.toString()) { backupJson.encodeToString(LocalDateSerializer, v) } }
        (DATE_EDGES + storedDates.take(100)).map { "\"$it\"" }.forEach { json ->
            row("json.date.read", json) { canonical(backupJson.decodeFromString(LocalDateSerializer, json)) }
        }
        repeat(20) {
            val list = List(random.nextInt(1, 5)) { decimals.random(random) }.joinToString(";")
            row("json.contextual", list) {
                backupJson.encodeToString(ListSerializer(ContextualSerializer(BigDecimal::class)), list.split(';').map(::BigDecimal))
            }
        }

        writeGolden(
            "stored-formats.tsv",
            listOf(
                "Written by StoredFormatsGoldenGenerator from the app's Converters and BackupSerializers (JDK ${System.getProperty("java.version")}). Do not edit.",
                "Columns: op, arguments, the app's answer: the TEXT/JSON written, or a read value as year|month|day[|hour|minute|second|nano], null, or THROW.",
            ),
            rows,
        )
    }

    private fun fields(v: LocalDateTime) =
        arrayOf(v.year, v.monthValue, v.dayOfMonth, v.hour, v.minute, v.second, v.nano).map(Int::toString).toTypedArray()

    private fun canonical(v: LocalDateTime) = canonicalDateTime(v.year, v.monthValue, v.dayOfMonth, v.hour, v.minute, v.second, v.nano)

    private fun canonical(v: LocalDate) = canonicalDate(v.year, v.monthValue, v.dayOfMonth)

    private fun randomDateTime(): LocalDateTime {
        val year = when (random.nextInt(20)) {
            in 0..14 -> random.nextInt(1990, 2041)
            in 15..17 -> random.nextInt(1, 10_000)
            18 -> random.nextInt(-9_999, 1)
            else -> random.nextInt(10_000, 1_000_000)
        }
        val month = random.nextInt(1, 13)
        val day = random.nextInt(1, LocalDate.of(year, month, 1).lengthOfMonth() + 1)
        val second = if (random.nextInt(4) == 0) 0 else random.nextInt(60)
        val nano = when (random.nextInt(10)) {
            in 0..3 -> 0
            in 4..5 -> random.nextInt(1000) * 1_000_000
            6 -> random.nextInt(1_000_000) * 1000
            else -> random.nextInt(1_000_000_000)
        }
        return LocalDateTime.of(year, month, day, random.nextInt(24), random.nextInt(60), second, nano)
    }

    private fun randomDecimal(): String {
        val digits = random.nextInt(1, if (random.nextInt(8) == 0) 30 else 12)
        val unscaled = BigInteger(buildString { repeat(digits) { append('0' + random.nextInt(10)) } })
        val value = BigDecimal(if (random.nextBoolean()) unscaled else unscaled.negate(), random.nextInt(-6, 12))
        return if (random.nextInt(3) == 0) value.stripTrailingZeros().toString() else value.toString()
    }

    /** One to three random edits: replace, delete, insert or cut. */
    private fun fuzz(text: String): String {
        var s = text
        repeat(random.nextInt(1, 4)) {
            val i = if (s.isEmpty()) 0 else random.nextInt(s.length)
            val c = FUZZ.random(random)
            s = when (random.nextInt(4)) {
                0 -> if (s.isEmpty()) "$c" else s.substring(0, i) + c + s.substring(i + 1)
                1 -> if (s.isEmpty()) s else s.removeRange(i, i + 1)
                2 -> s.substring(0, i) + c + s.substring(i)
                else -> s.substring(0, i)
            }
        }
        return s
    }

    private companion object {
        const val FUZZ = "0123456789012345 -:T.t+Z\u0663\uFF12"

        val DECIMALS = listOf(
            "0", "0.00", "450.00", "1E+3", "1000", "0.0000001", "-0E+2", "123.4500", "1.235", "-7.50",
            "12345678901234567890.123", "4.5E+2", "1e3", "0.1", "99999999999999.99",
        )

        val JSON_DECIMALS = listOf(
            "\"499.00\"", "499.00", "\"1E+3\"", "1e3", "\"abc\"", "\" 1\"", "\"\"", "null", "\"-0.00\"",
            "12345678901234567890.123", "\"\\u0661\\u0662\"", "true", "\"1,000\"", "-5", "\"0E-7\"",
        )

        val DATE_TIME_EDGES = listOf(
            // The app's StoredDateTimeParseTest list.
            "2026-11-01T00:00", "2026-11-01T00:00:00", "2026-11-01 00:00:00",
            "2026-11-15T12:00:00.5", "2026-11-15T12:00:00.000000001", "2026-11-15T12:00:00.123456789",
            "2026-10-31 24:00:00", "2026-02-30 10:00:00", "2026-02-29 10:00:00", "2024-02-29 10:00:00",
            "2026-10-31T24:00:00", "2026-02-30T10:00:00", "2026-13-01T10:00:00", "2026-11-01T10:60:00",
            "2026-11-01t10:00:00", "2026-11-01 10:00", "2026-11-01 10:00:00.5", "2026-11-01T10:00:00.",
            "2026-11-01T10:00:00.1234567890", "2026-11-01T10:00:0", "2026-11-01T1a:00:00", "+12026-11-01T10:00:00",
            "2026-11-01", "", "garbage", "2026-11-01T10:00:00Z", "2026-11-01T10:00:00,5", "\uFF12\uFF10\uFF12\uFF16-11-01T10:00:00",
            "0000-01-01T10:00:00", "0000-01-01 10:00:00",
            // More: SMART clamping and 24:00, signs and widths, fractions, trailing text.
            "2026-04-31 10:00:00", "2026-12-31 24:00:00", "2024-02-30 24:00:00", "2026-10-31 24:00:01",
            "2026-10-31 24:01:00", "2026-10-31 25:00:00", "2026-10-32 10:00:00", "2026-00-10 10:00:00",
            "2026-11-01 10:00:60", "2026-11-01T23:59:59.999999999", "2026-11-01T00:00:00.000",
            "2026-11-01 00:00:00.000", "+10000-01-01 00:00:00", "10000-01-01 00:00:00", "-2026-11-01 10:00:00",
            "+2026-11-01T10:00", "-2026-11-01T10:00", "-0000-11-01T10:00", "-0001-01-01T00:00:00", "+10000-01-01T00:00",
            "12026-11-01T10:00", "2026-11-01T1:00:00", "2026-1-01T10:00", "2026-11-01T10", "2026-11-01T10:00:60",
            "2026-11-01 10:00:00 ", " 2026-11-01T10:00:00", "2026-11-01T10:00:00.5.", "2026-11-01T10:00:5",
            "2026-11-01T10:00:00.00000000001", "2026-11-01T10:00:00.12a", "2026-11-01 10:00:0", "2026-11-01X10:00:00",
            "2026-11-01T24:00", "2026-11-01 00:00:00Z", "2026-11-01T10:00:00+03:00", "2026-11-01t10:00",
        )

        val DATE_EDGES = listOf(
            "2026-11-01", "0000-00-00", "", " ", "   ", "2026-02-30", "2024-02-29", "2026-02-29", "+12026-01-01",
            "12026-01-01", "-0001-01-01", "-0000-01-01", "2026-11-01T00:00", "2026-11-1", "2026-13-01", "2026-11-01 ",
            "0000-01-01", "garbage", "2026/11/01", "\u0662026-11-01",
        )
    }
}
