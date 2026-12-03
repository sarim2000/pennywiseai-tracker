package com.pennywiseai.tracker.data.database.converter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.random.Random

/** The fast path must read every stored date-time exactly as the formatters did. */
class StoredDateTimeParseTest {
    private val converters = Converters()

    /** What toLocalDateTime did before the fast path. */
    private fun formatterParse(text: String): Result<LocalDateTime> = runCatching {
        try {
            LocalDateTime.parse(text, DateTimeFormatter.ISO_LOCAL_DATE_TIME)
        } catch (e: Exception) {
            LocalDateTime.parse(text, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
        }
    }

    private fun assertSameAsFormatters(text: String) {
        val expected = formatterParse(text)
        val actual = runCatching { converters.toLocalDateTime(text)!! }
        assertEquals("value for \"$text\"", expected.getOrNull(), actual.getOrNull())
        assertEquals("rejection for \"$text\"", expected.isFailure, actual.isFailure)
    }

    @Test
    fun `stored shapes read the same as with the formatters`() {
        val random = Random(1)
        repeat(5_000) {
            val value = LocalDateTime.of(
                random.nextInt(1990, 2040), random.nextInt(1, 13), random.nextInt(1, 29),
                random.nextInt(0, 24), random.nextInt(0, 60), random.nextInt(0, 60),
                if (random.nextBoolean()) 0 else random.nextInt(0, 1_000_000_000),
            )
            assertSameAsFormatters(converters.fromLocalDateTime(value)!!)
            assertSameAsFormatters(value.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")))
            assertSameAsFormatters(value.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")))
        }
    }

    @Test
    fun `edge cases read, adjust or fail as with the formatters`() {
        listOf(
            "2026-11-01T00:00", "2026-11-01T00:00:00", "2026-11-01 00:00:00",
            "2026-11-15T12:00:00.5", "2026-11-15T12:00:00.000000001", "2026-11-15T12:00:00.123456789",
            // Adjusted by the spaced pattern's lenient resolver, rejected by ISO.
            "2026-10-31 24:00:00", "2026-02-30 10:00:00", "2026-02-29 10:00:00", "2024-02-29 10:00:00",
            // Rejected or left to the formatters.
            "2026-10-31T24:00:00", "2026-02-30T10:00:00", "2026-13-01T10:00:00", "2026-11-01T10:60:00",
            "2026-11-01t10:00:00", "2026-11-01 10:00", "2026-11-01 10:00:00.5", "2026-11-01T10:00:00.",
            "2026-11-01T10:00:00.1234567890", "2026-11-01T10:00:0", "2026-11-01T1a:00:00", "+12026-11-01T10:00:00",
            "2026-11-01", "", "garbage", "2026-11-01T10:00:00Z", "2026-11-01T10:00:00,5", "２０２６-11-01T10:00:00",
            "0000-01-01T10:00:00", "0000-01-01 10:00:00",
        ).forEach(::assertSameAsFormatters)
    }

    @Test
    fun `shapes the fast path does not know are left to the formatters`() {
        listOf("2026-11-01 10:00", "2026-11-01t10:00:00", "2026-10-31 24:00:00", "2026-02-30 10:00:00")
            .forEach { assertNull(it, parseStoredDateTime(it)) }
    }
}
