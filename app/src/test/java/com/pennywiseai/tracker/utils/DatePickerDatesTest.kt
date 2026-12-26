package com.pennywiseai.tracker.utils

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone

class DatePickerDatesTest {

    private val nov8 = LocalDate.of(2026, 11, 8)

    @Test
    fun `picker millis round-trip to the same day west and east of UTC`() {
        val original = TimeZone.getDefault()
        try {
            for (zone in listOf("America/New_York", "Asia/Kolkata")) {
                TimeZone.setDefault(TimeZone.getTimeZone(zone))
                // Picking 8 Nov and pressing OK keeps 8 Nov.
                assertEquals(zone, nov8, nov8.toUtcMillis().toUtcDate())
                // A stored local-midnight date reopens the picker on that same day.
                val storedLocalMidnight = nov8.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                val pickerMillis = Instant.ofEpochMilli(storedLocalMidnight)
                    .atZone(ZoneId.systemDefault()).toLocalDate().toUtcMillis()
                assertEquals(zone, nov8, pickerMillis.toUtcDate())
            }
        } finally {
            TimeZone.setDefault(original)
        }
    }
}
