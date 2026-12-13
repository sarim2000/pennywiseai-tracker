package com.pennywiseai.tracker.worker

import com.pennywiseai.tracker.data.database.entity.GoalEntity
import com.pennywiseai.tracker.data.repository.GoalRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

class MonthlyGoalProgressWorkerTest {

    private val zone = ZoneId.of("Asia/Kolkata")

    @Test
    fun `nextRun schedules for Day 1 at 12_00 AM`() {
        val midMonth = ZonedDateTime.of(2026, 11, 27, 15, 30, 0, 0, zone)
        val next = MonthlyGoalProgressWorker.nextRun(midMonth)

        assertEquals(2026, next.year)
        assertEquals(12, next.monthValue)
        assertEquals(1, next.dayOfMonth)
        assertEquals(0, next.hour)
        assertEquals(0, next.minute)
        assertEquals(0, next.second)
    }

    @Test
    fun `nextRun rolls over year on December`() {
        val decDate = ZonedDateTime.of(2026, 12, 15, 10, 0, 0, 0, zone)
        val next = MonthlyGoalProgressWorker.nextRun(decDate)

        assertEquals(2027, next.year)
        assertEquals(1, next.monthValue)
        assertEquals(1, next.dayOfMonth)
        assertEquals(0, next.hour)
    }

    @Test
    fun `nextRun on Day 1 after midnight schedules for the following month`() {
        val dayOneMorning = ZonedDateTime.of(2026, 12, 1, 0, 0, 5, 0, zone)
        val next = MonthlyGoalProgressWorker.nextRun(dayOneMorning)

        assertEquals(2027, next.year)
        assertEquals(1, next.monthValue)
        assertEquals(1, next.dayOfMonth)
    }

    @Test
    fun `goal on track when behind is zero and behind when behind is positive`() {
        val today = LocalDate.of(2026, 11, 1)
        val created = LocalDateTime.of(2026, 1, 1, 0, 0)
        val due = LocalDate.of(2026, 12, 31)

        val onTrackGoal = GoalEntity(
            id = 1L,
            name = "Emergency Fund",
            targetAmount = BigDecimal("12000"),
            currency = "INR",
            alreadySaved = BigDecimal("11000"),
            dueDate = due,
            createdAt = created
        )
        val progressOnTrack = GoalRules.progress(onTrackGoal, emptyList(), today)
        assertEquals(BigDecimal.ZERO, progressOnTrack.behind)
        assertTrue(progressOnTrack.isActive)

        val behindGoal = GoalEntity(
            id = 2L,
            name = "Vacation",
            targetAmount = BigDecimal("12000"),
            currency = "INR",
            alreadySaved = BigDecimal("1000"),
            dueDate = due,
            createdAt = created
        )
        val progressBehind = GoalRules.progress(behindGoal, emptyList(), today)
        assertTrue(progressBehind.behind > BigDecimal.ZERO)
        assertTrue(progressBehind.isActive)
    }
}
