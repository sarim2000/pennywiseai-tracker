package com.pennywiseai.shared.domain.loans

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Synthetic values. JOD has three decimals: 10.005 JOD is 10005. */
class LoansTest {

    @Test
    fun aLoanNeedsAPersonADirectionACurrencyAndAnAmountAboveZero() {
        assertNull(Loans.loanProblem("Test Person", Loans.LENT, 50_000, "JOD"))
        assertNull(Loans.loanProblem("Test Person", Loans.BORROWED, 1, "jod"))
        assertNotNull(Loans.loanProblem("  ", Loans.LENT, 50_000, "JOD"))
        assertNotNull(Loans.loanProblem("Test Person", "GIFT", 50_000, "JOD"))
        assertNotNull(Loans.loanProblem("Test Person", Loans.LENT, 50_000, "JD"))
        assertNotNull(Loans.loanProblem("Test Person", Loans.LENT, 0, "JOD"))
        assertNotNull(Loans.loanProblem("Test Person", Loans.LENT, -1, "JOD"))
    }

    @Test
    fun aPaymentIsInTheLoansCurrencyAndAboveZero() {
        assertEquals("This loan is in JOD. Record the payment in JOD, not USD.", Loans.paymentProblem("JOD", 10_000, "USD"))
        assertNull(Loans.paymentProblem("JOD", 10_005, "jod"))
        assertNotNull(Loans.paymentProblem("JOD", 0, "JOD"))
        assertNotNull(Loans.paymentProblem("JOD", -1, "JOD"))
    }

    @Test
    fun lendFiftyGetTwentyBackLeavesThirty() {
        assertEquals(30_000L, Loans.remainingMinor(50_000, listOf(20_000)))
        // 10.005 JOD - 3.001 - 7.004 is settled, to the fils.
        assertEquals(0L, Loans.remainingMinor(10_005, listOf(3_001, 7_004)))
        assertEquals(10_005L, Loans.remainingMinor(10_005, emptyList()))
    }

    @Test
    fun whatIsLeftNeverGoesBelowZeroOrOverflows() {
        assertNotNull(Loans.remainingProblem(Loans.remainingMinor(50_000, listOf(50_001))))
        assertNull(Loans.remainingProblem(Loans.remainingMinor(50_000, listOf(50_000))))
        assertNull(Loans.remainingMinor(Long.MIN_VALUE, listOf(1)))
        assertNull(Loans.remainingMinor(Long.MAX_VALUE, listOf(-1)))
        assertNotNull(Loans.remainingProblem(null))
    }
}
