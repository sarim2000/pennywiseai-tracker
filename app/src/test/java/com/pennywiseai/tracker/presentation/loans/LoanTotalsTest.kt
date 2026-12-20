package com.pennywiseai.tracker.presentation.loans

import com.pennywiseai.tracker.data.database.entity.LoanDirection
import com.pennywiseai.tracker.data.database.entity.LoanEntity
import com.pennywiseai.tracker.utils.Money
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal

class LoanTotalsTest {

    private fun loan(direction: LoanDirection, amount: String, currency: String) = LoanEntity(
        personName = "A",
        direction = direction,
        originalAmount = BigDecimal(amount),
        remainingAmount = BigDecimal(amount),
        currency = currency
    )

    private val loans = listOf(
        loan(LoanDirection.LENT, "1000", "INR"),
        loan(LoanDirection.LENT, "50", "USD"),
        loan(LoanDirection.LENT, "20", "XYZ"),
        loan(LoanDirection.BORROWED, "30", "USD"),
    )

    @Test
    fun `native mode keeps every currency apart`() {
        val (lent, borrowed) = loanTotals(loans, null) { _, _, _ -> error("no conversion in native mode") }
        assertEquals(
            mapOf("INR" to Money(BigDecimal("1000"), "INR"), "USD" to Money(BigDecimal("50"), "USD"), "XYZ" to Money(BigDecimal("20"), "XYZ")),
            lent
        )
        assertEquals(mapOf("USD" to Money(BigDecimal("30"), "USD")), borrowed)
    }

    @Test
    fun `unified mode converts, and a loan with no rate keeps its own currency`() {
        val rates = mapOf("USD" to BigDecimal("80"), "INR" to BigDecimal.ONE)
        val (lent, borrowed) = loanTotals(loans, "INR") { amount, from, _ -> rates[from]?.let { amount * it } }
        assertEquals(
            mapOf("INR" to Money(BigDecimal("5000"), "INR"), "XYZ" to Money(BigDecimal("20"), "XYZ")),
            lent
        )
        assertEquals(mapOf("INR" to Money(BigDecimal("2400"), "INR")), borrowed)
    }
}
