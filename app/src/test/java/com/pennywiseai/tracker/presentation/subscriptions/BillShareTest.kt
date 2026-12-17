package com.pennywiseai.tracker.presentation.subscriptions

import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.data.database.entity.isShared
import com.pennywiseai.tracker.data.database.entity.myShare
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class BillShareTest {

    private fun bill(amount: String, share: String? = null, people: Int? = null) = SubscriptionEntity(
        merchantName = "Streamer", amount = BigDecimal(amount), nextPaymentDate = null,
        myShareAmount = share?.let(::BigDecimal), shareSplitCount = people,
    )

    private fun assertAmount(expected: String, actual: BigDecimal?) =
        assertEquals(0, BigDecimal(expected).compareTo(actual))

    @Test
    fun `a bill that isn't shared is all yours`() {
        val sub = bill("300")
        assertAmount("300", sub.myShare())
        assertFalse(sub.isShared)
    }

    @Test
    fun `a fixed share is your part`() {
        val sub = bill("300", share = "120")
        assertAmount("120", sub.myShare())
        assertTrue(sub.isShared)
    }

    @Test
    fun `a fixed share never counts more than a bill whose price dropped`() {
        assertAmount("250", bill("250", share = "280").myShare())
    }

    @Test
    fun `a bill split equally divides by the people, you included`() {
        val sub = bill("300", people = 3)
        assertAmount("100", sub.myShare())
        assertTrue(sub.isShared)
    }

    @Test
    fun `an uneven split keeps the fraction for the display to round`() {
        assertAmount("33.33333333333333", bill("100", people = 3).myShare().round(java.math.MathContext(16)))
    }

    @Test
    fun `a split between one person isn't a split`() {
        val sub = bill("300", people = 1)
        assertAmount("300", sub.myShare())
        assertFalse(sub.isShared)
    }

    @Test
    fun `a fixed share can be anything from zero up to the bill`() {
        val bill = BigDecimal("300")
        assertNull(BillShareInput(BillShareMode.FIXED, amountText = "0").error(bill))
        assertNull(BillShareInput(BillShareMode.FIXED, amountText = "300").error(bill))
        assertEquals(BillShareError.AMOUNT_TOO_HIGH, BillShareInput(BillShareMode.FIXED, amountText = "300.01").error(bill))
        assertEquals(BillShareError.AMOUNT_INVALID, BillShareInput(BillShareMode.FIXED, amountText = "").error(bill))
        assertEquals(BillShareError.AMOUNT_INVALID, BillShareInput(BillShareMode.FIXED, amountText = "abc").error(bill))
    }

    @Test
    fun `a fixed share is checked against the bill only once the bill reads`() {
        assertNull(BillShareInput(BillShareMode.FIXED, amountText = "500").error(null))
    }

    @Test
    fun `an equal split needs two people or more`() {
        assertEquals(BillShareError.TOO_FEW_PEOPLE, BillShareInput(BillShareMode.EQUAL, peopleText = "").error(null))
        assertEquals(BillShareError.TOO_FEW_PEOPLE, BillShareInput(BillShareMode.EQUAL, peopleText = "1").error(null))
        assertNull(BillShareInput(BillShareMode.EQUAL, peopleText = "2").error(null))
    }

    @Test
    fun `an equal split shows each person's part`() {
        assertAmount("75", BillShareInput(BillShareMode.EQUAL, peopleText = "4").equalShare(BigDecimal("300")))
        assertNull(BillShareInput(BillShareMode.EQUAL, peopleText = "1").equalShare(BigDecimal("300")))
        assertNull(BillShareInput(BillShareMode.EQUAL, peopleText = "4").equalShare(null))
    }

    @Test
    fun `only the picked mode is stored, so switching mode drops the other`() {
        val typed = BillShareInput(BillShareMode.FIXED, amountText = "120", peopleText = "3")
        assertEquals(BigDecimal("120") to null, typed.toColumns())
        assertEquals(null to 3, typed.copy(mode = BillShareMode.EQUAL).toColumns())
        assertEquals(null to null, typed.copy(mode = BillShareMode.NONE).toColumns())
    }

    @Test
    fun `the sheet opens on the bill's stored share`() {
        assertEquals(BillShareInput(BillShareMode.NONE), BillShareInput.of(bill("300")))
        assertEquals(BillShareInput(BillShareMode.FIXED, amountText = "120.5"), BillShareInput.of(bill("300", share = "120.50")))
        assertEquals(BillShareInput(BillShareMode.EQUAL, peopleText = "3"), BillShareInput.of(bill("300", people = 3)))
    }
}
