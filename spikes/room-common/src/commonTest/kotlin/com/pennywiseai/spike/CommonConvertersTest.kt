package com.pennywiseai.spike

import com.pennywiseai.spike.compat.Decimal
import com.pennywiseai.tracker.data.database.converter.Converters
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals

/** The spike's common Converters write and read the app's stored TEXT (see StoredDateTimeParseTest). */
class CommonConvertersTest {
    private val converters = Converters()

    @Test
    fun writesIsoLocalDateTimeText() {
        assertEquals("2026-01-15T12:00:00", converters.fromLocalDateTime(LocalDateTime(2026, 1, 15, 12, 0)))
        assertEquals("2026-01-15T12:00:05.12", converters.fromLocalDateTime(LocalDateTime(2026, 1, 15, 12, 0, 5, 120_000_000)))
        assertEquals("2026-01-15", converters.fromLocalDate(LocalDate(2026, 1, 15)))
    }

    @Test
    fun readsEveryStoredShape() {
        val noon = LocalDateTime(2026, 1, 15, 12, 0)
        listOf("2026-01-15T12:00", "2026-01-15T12:00:00", "2026-01-15 12:00:00").forEach {
            assertEquals(noon, converters.toLocalDateTime(it), it)
        }
        assertEquals(null, converters.toLocalDate("0000-00-00"))
    }

    @Test
    fun keepsTheDecimalText() {
        assertEquals("250.50", converters.fromBigDecimal(converters.toBigDecimal("250.50")))
        assertEquals("250.50", converters.fromBigDecimal(Decimal("250.50")))
    }
}
