package com.pennywiseai.shared.domain.money

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LinkedMovementsTest {
    @Test
    fun sharesUseOneBalanceWithoutOverflow() {
        assertEquals(1_005L, LinkedMovements.availableMinor(5_005, listOf(3_000, 1_000)))
        assertEquals(0L, LinkedMovements.availableMinor(5_005, listOf(3_000, 2_005)))
        assertEquals(0L, LinkedMovements.availableMinor(Long.MAX_VALUE, listOf(Long.MAX_VALUE, 1)))
    }

    @Test
    fun onlySameCurrencyOrdinaryTransactionsWithTheRightDirectionAreEligible() {
        assertTrue(LinkedMovements.eligible(LinkedMovementKind.GOAL, "EXPENSE", false, "USD", "USD"))
        assertTrue(LinkedMovements.eligible(LinkedMovementKind.REPAYMENT_RECEIVED, "INCOME", false, "JOD", "jod"))
        assertFalse(LinkedMovements.eligible(LinkedMovementKind.REPAYMENT_SENT, "INCOME", false, "JOD", "JOD"))
        assertFalse(LinkedMovements.eligible(LinkedMovementKind.GOAL, "TRANSFER", false, "JOD", "JOD"))
        assertFalse(LinkedMovements.eligible(LinkedMovementKind.GOAL, "INCOME", true, "JOD", "JOD"))
        assertFalse(LinkedMovements.eligible(LinkedMovementKind.GOAL, "INCOME", false, "JOD", "USD"))
    }

    @Test
    fun editingCannotShrinkOrRetagTheMoneyAlreadyShared() {
        assertTrue(LinkedMovements.canKeepSource("EXPENSE", "EXPENSE", "JOD", "JOD", 1_005, false, listOf(1_005)))
        assertFalse(LinkedMovements.canKeepSource("EXPENSE", "EXPENSE", "JOD", "JOD", 1_004, false, listOf(1_005)))
        assertFalse(LinkedMovements.canKeepSource("EXPENSE", "INCOME", "JOD", "JOD", 1_005, false, listOf(1_005)))
        assertFalse(LinkedMovements.canKeepSource("INCOME", "INCOME", "JOD", "JOD", 1_005, true, listOf(1_005)))
        assertFalse(LinkedMovements.canKeepSource("EXPENSE", "EXPENSE", "JOD", "USD", 1_005, false, listOf(1_005)))
    }
}
