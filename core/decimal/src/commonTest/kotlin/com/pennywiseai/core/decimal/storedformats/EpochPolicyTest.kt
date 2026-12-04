package com.pennywiseai.core.decimal.storedformats

import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.format
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * The proposed policy for legacy iOS epoch milliseconds (docs/stored-formats.md): read them as
 * civil date-times in one recorded zone, and write them as Android's TEXT. Pins what kotlinx-datetime
 * does on DST gap and overlap days on every target.
 */
@OptIn(ExperimentalTime::class)
class EpochPolicyTest {
    private fun civilText(epochMillis: Long, zone: String): String =
        Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(TimeZone.of(zone)).format(JavaTimeText.ISO_LOCAL_DATE_TIME)

    @Test
    fun epochMillisBecomeAndroidText() {
        // 2026-12-04T09:30:15.120Z
        assertEquals("2026-12-04T15:00:15.12", civilText(1_796_376_615_120, "Asia/Kolkata"))
        assertEquals("2026-12-04T12:30:15.12", civilText(1_796_376_615_120, "Asia/Amman"))
        assertEquals("2026-12-04T04:30:15.12", civilText(1_796_376_615_120, "America/New_York"))
    }

    @Test
    fun anOverlapHourRepeatsItsCivilTimes() {
        // 2026-11-01 in New York: 01:30 EDT (05:30Z) and 01:30 EST (06:30Z) read the same.
        assertEquals("2026-11-01T01:30:00", civilText(1_793_511_000_000, "America/New_York"))
        assertEquals("2026-11-01T01:30:00", civilText(1_793_514_600_000, "America/New_York"))
        // 2026-10-25 in London: 01:30 BST (00:30Z) and 01:30 GMT (01:30Z).
        assertEquals("2026-10-25T01:30:00", civilText(1_792_888_200_000, "Europe/London"))
        assertEquals("2026-10-25T01:30:00", civilText(1_792_891_800_000, "Europe/London"))
    }

    @Test
    fun noInstantFallsInAGap() {
        // 2026-03-08 in New York jumps from 01:59:59.999 EST to 03:00 EDT.
        assertEquals("2026-03-08T01:59:59.999", civilText(1_772_953_199_999, "America/New_York"))
        assertEquals("2026-03-08T03:00:00", civilText(1_772_953_200_000, "America/New_York"))
        // Lord Howe Island moves by 30 minutes: 01:59:59.999 → 02:30 on 2026-10-04.
        assertEquals("2026-10-04T01:59:59.999", civilText(1_791_041_399_999, "Australia/Lord_Howe"))
        assertEquals("2026-10-04T02:30:00", civilText(1_791_041_400_000, "Australia/Lord_Howe"))
    }

    @Test
    fun goingBackAGapTimeMovesForwardAndAnOverlapTimeTakesTheEarlierOffset() {
        val newYork = TimeZone.of("America/New_York")
        // 02:30 doesn't exist on 2026-03-08: it becomes 03:30 EDT (07:30Z), as java.time's ZonedDateTime.of does.
        assertEquals(1_772_955_000_000, LocalDateTime(2026, 3, 8, 2, 30).toInstant(newYork).toEpochMilliseconds())
        // 01:30 happens twice on 2026-11-01: the earlier, EDT (05:30Z).
        assertEquals(1_793_511_000_000, LocalDateTime(2026, 11, 1, 1, 30).toInstant(newYork).toEpochMilliseconds())
    }
}
