package com.pennywiseai.tracker.worker

import com.pennywiseai.tracker.data.preferences.TagsReviewPeriod
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime

class TagsReviewWorkerTest {

    private val zone = ZoneId.of("Asia/Kolkata")

    @Test
    fun `nextRun PAST_DAY schedules next midnight`() {
        val now = ZonedDateTime.of(2026, 12, 5, 16, 30, 0, 0, zone)
        val next = TagsReviewWorker.nextRun(now, TagsReviewPeriod.PAST_DAY)

        assertEquals(ZonedDateTime.of(2026, 12, 6, 0, 0, 0, 0, zone), next)
    }

    @Test
    fun `nextRun PAST_WEEK schedules next Monday midnight`() {
        // 2026-12-05 is Saturday; next Monday is 2026-12-07
        val saturday = ZonedDateTime.of(2026, 12, 5, 16, 30, 0, 0, zone)
        assertEquals(DayOfWeek.SATURDAY, saturday.dayOfWeek)

        val next = TagsReviewWorker.nextRun(saturday, TagsReviewPeriod.PAST_WEEK)
        assertEquals(ZonedDateTime.of(2026, 12, 7, 0, 0, 0, 0, zone), next)
        assertEquals(DayOfWeek.MONDAY, next.dayOfWeek)
    }

    @Test
    fun `nextRun PAST_WEEK on Monday schedules following Monday midnight`() {
        val monday = ZonedDateTime.of(2026, 12, 7, 0, 0, 5, 0, zone)
        val next = TagsReviewWorker.nextRun(monday, TagsReviewPeriod.PAST_WEEK)

        assertEquals(ZonedDateTime.of(2026, 12, 14, 0, 0, 0, 0, zone), next)
    }

    @Test
    fun `nextRun PAST_MONTH rolls over year in December`() {
        val dec = ZonedDateTime.of(2026, 12, 15, 10, 0, 0, 0, zone)
        val next = TagsReviewWorker.nextRun(dec, TagsReviewPeriod.PAST_MONTH)

        assertEquals(ZonedDateTime.of(2027, 1, 1, 0, 0, 0, 0, zone), next)
    }

    @Test
    fun `completedWindow PAST_DAY covers yesterday`() {
        val now = ZonedDateTime.of(2026, 12, 6, 0, 5, 0, 0, zone)
        val (start, end) = TagsReviewWorker.completedWindow(now, TagsReviewPeriod.PAST_DAY)

        assertEquals(ZonedDateTime.of(2026, 12, 5, 0, 0, 0, 0, zone), start)
        assertEquals(ZonedDateTime.of(2026, 12, 6, 0, 0, 0, 0, zone), end)
    }

    @Test
    fun `completedWindow PAST_WEEK covers previous Monday to current Monday`() {
        val monday = ZonedDateTime.of(2026, 12, 7, 0, 1, 0, 0, zone)
        val (start, end) = TagsReviewWorker.completedWindow(monday, TagsReviewPeriod.PAST_WEEK)

        assertEquals(ZonedDateTime.of(2026, 11, 30, 0, 0, 0, 0, zone), start)
        assertEquals(ZonedDateTime.of(2026, 12, 7, 0, 0, 0, 0, zone), end)
    }

    @Test
    fun `completedWindow PAST_MONTH covers previous calendar month`() {
        val janFirst = ZonedDateTime.of(2027, 1, 1, 0, 2, 0, 0, zone)
        val (start, end) = TagsReviewWorker.completedWindow(janFirst, TagsReviewPeriod.PAST_MONTH)

        assertEquals(ZonedDateTime.of(2026, 12, 1, 0, 0, 0, 0, zone), start)
        assertEquals(ZonedDateTime.of(2027, 1, 1, 0, 0, 0, 0, zone), end)
    }
}
