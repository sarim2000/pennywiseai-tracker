package com.pennywiseai.shared.domain.goals

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Synthetic values. JOD has three decimals: 10.005 JOD is 10005. */
class SavingsGoalsTest {

    @Test
    fun aGoalNeedsANameACurrencyAndATargetAboveZero() {
        assertNull(SavingsGoals.goalProblem("Test Goal", 500_000, "JOD", alreadySavedMinor = 0))
        assertNull(SavingsGoals.goalProblem("Test Goal", 500_000, "jod", alreadySavedMinor = 10_005))
        assertNotNull(SavingsGoals.goalProblem("  ", 500_000, "JOD", 0))
        assertNotNull(SavingsGoals.goalProblem("Test Goal", 0, "JOD", 0))
        assertNotNull(SavingsGoals.goalProblem("Test Goal", -1, "JOD", 0))
        assertNotNull(SavingsGoals.goalProblem("Test Goal", 500_000, "JD", 0))
        assertNotNull(SavingsGoals.goalProblem("Test Goal", 500_000, "123", 0))
        assertNotNull(SavingsGoals.goalProblem("Test Goal", 500_000, "J D", 0))
        assertNull(SavingsGoals.goalProblem("Test Goal", 500_000, " jod ", 0))
        assertNotNull(SavingsGoals.goalProblem("Test Goal", 500_000, "JOD", alreadySavedMinor = -1))
    }

    @Test
    fun usdIsNeverPutIntoAJodGoal() {
        val problem = SavingsGoals.contributionProblem("JOD", 10_000, "USD")
        assertEquals("This goal is in JOD. Add money in JOD, not USD.", problem)
        assertNull(SavingsGoals.contributionProblem("JOD", 10_005, "jod"))
        // A withdrawal is a negative contribution; nothing at all is not one.
        assertNull(SavingsGoals.contributionProblem("JOD", -2_500, "JOD"))
        assertNotNull(SavingsGoals.contributionProblem("JOD", 0, "JOD"))
    }

    @Test
    fun savedIsWhatWasAlreadySetAsidePlusEveryContributionInMinorUnits() {
        // 10.005 + 3.001 + 7.004 - 2.500 JOD
        assertEquals(17_510L, SavingsGoals.savedMinor(10_005, listOf(3_001, 7_004, -2_500)))
        assertEquals(0L, SavingsGoals.savedMinor(0, emptyList()))
    }

    @Test
    fun savedNeverGoesBelowZeroOrOverflows() {
        assertNotNull(SavingsGoals.savedProblem(SavingsGoals.savedMinor(1_000, listOf(-1_001))))
        assertNull(SavingsGoals.savedProblem(SavingsGoals.savedMinor(1_000, listOf(-1_000))))
        assertNull(SavingsGoals.savedMinor(Long.MAX_VALUE, listOf(1)))
        assertNull(SavingsGoals.savedMinor(Long.MIN_VALUE, listOf(-1)))
        assertNotNull(SavingsGoals.savedProblem(null))
    }

    @Test
    fun progressRunsFromNothingToTheTargetAndStopsThere() {
        assertEquals(0.0, SavingsGoals.fraction(0, 500_000))
        assertEquals(0.25, SavingsGoals.fraction(125_000, 500_000))
        assertEquals(1.0, SavingsGoals.fraction(600_000, 500_000))
        assertEquals(0.0, SavingsGoals.fraction(100, 0))
    }
}
