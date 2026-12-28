package com.pennywiseai.core.dates

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.nanoseconds

/** On the JVM these run against java.time itself, so each expectation is the JDK's. */
class DatesTest {
    @Test
    fun monthStepsClampToTheLastDay() {
        assertEquals(localDateOf(2026, 2, 28), localDateOf(2026, 1, 31).plusMonths(1))
        assertEquals(localDateOf(2028, 2, 29), localDateOf(2028, 1, 31).plusMonths(1))
        assertEquals(localDateOf(2025, 11, 30), localDateOf(2026, 3, 31).plusMonths(-4))
        assertEquals(localDateOf(2027, 1, 1), localDateOf(2026, 12, 31).plusDays(1))
        assertEquals(listOf(28, 29, 28, 29), listOf(2026, 2028, 2100, 2000).map { localDateOf(it, 2, 1).lengthOfMonth() })
    }

    @Test
    fun impossibleValuesThrow() {
        assertFails { localDateOf(2026, 2, 29) }
        assertFails { localDateOf(2026, 13, 1) }
        assertFails { localDateOf(2026, 4, 1).withDayOfMonth(31) }
        assertFails { localDateTimeOf(localDateOf(2026, 1, 1), 24, 0) }
    }

    @Test
    fun comparesAndEquals() {
        val day = localDateOf(2026, 12, 28)
        assertTrue(day < day.plusDays(1) && day > day.plusMonths(-1) && day.compareTo(day) == 0)
        val noon = localDateTimeOf(day, 12, 0)
        assertTrue(noon < localDateTimeOf(day, 12, 0, 0, 1))
        assertEquals(noon, localDateTimeOf(localDateOf(2026, 12, 28), 12, 0))
        assertEquals(noon.hashCode(), localDateTimeOf(localDateOf(2026, 12, 28), 12, 0).hashCode())
        assertNotEquals(noon, localDateTimeOf(day.plusDays(1), 12, 0))
        assertEquals(day, noon.toLocalDate())
    }

    @Test
    fun nowIsAReadableStoredValue() {
        val now = currentDateTime()
        assertEquals(now, StoredDates.readDateTime(StoredDates.write(now)))
        assertTrue(currentDate() >= now.toLocalDate())
    }

    @Test
    fun storedText() {
        val day = localDateOf(2026, 11, 1)
        assertEquals("2026-11-01T10:00:00", StoredDates.write(localDateTimeOf(day, 10, 0)))
        assertEquals("2026-11-01T10:00:00.5", StoredDates.write(localDateTimeOf(day, 10, 0, 0, 500_000_000)))
        assertEquals(localDateTimeOf(day, 0, 0), StoredDates.readDateTime("2026-10-31 24:00:00"))
        assertEquals(day, StoredDates.readDateOrNull("2026-11-01"))
        assertNull(StoredDates.readDateOrNull("0000-00-00"))
        assertFails { StoredDates.readDateTime("garbage") }
    }

    @Test
    fun durationBetweenTwoTimes() {
        val start = localDateTimeOf(localDateOf(2026, 12, 31), 23, 59, 59, 999_999_999)
        val end = localDateTimeOf(localDateOf(2027, 1, 1), 1, 0)
        assertEquals(1.hours + 1.nanoseconds, start.durationUntil(end))
        assertEquals(-(1.hours + 1.nanoseconds), end.durationUntil(start))
        assertEquals(366.days, localDateTimeOf(localDateOf(2024, 1, 1), 0, 0).durationUntil(localDateTimeOf(localDateOf(2025, 1, 1), 0, 0)))
    }

    /** 20,000 random steps folded into one number, the same on the JDK and on iOS. */
    @Test
    fun arithmeticMatchesTheJdk() {
        val random = Random(20261228)
        var digest = 0L
        repeat(20_000) {
            val year = if (random.nextInt(10) == 0) random.nextInt(-9_999, 100_000) else random.nextInt(1970, 2100)
            val start = localDateOf(year, random.nextInt(1, 13), random.nextInt(1, 29)).plusDays(random.nextLong(0, 4))
            val moved = start.plusMonths(random.nextLong(-500, 500)).plusDays(random.nextLong(-5_000, 5_000))
            val at = localDateTimeOf(moved, random.nextInt(24), random.nextInt(60), random.nextInt(60) * random.nextInt(2), random.nextInt(1000) * 1_000_000)
            val line = "$start $moved $at ${StoredDates.write(at)} ${moved.lengthOfMonth()} ${start.compareTo(moved).coerceIn(-1, 1)}"
            digest = line.fold(digest) { sum, c -> sum * 31 + c.code }
        }
        assertEquals(-2650707115737295553L, digest)
    }
}
