package com.pennywiseai.tracker.presentation.accounts

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

class BilledUnbilledTest {

    private fun tx(id: Long, amount: Int, day: Int, currency: String = "INR", type: TransactionType = TransactionType.CREDIT) =
        TransactionEntity(
            id = id, amount = BigDecimal(amount), merchantName = "Shop", category = "Food",
            transactionType = type, dateTime = LocalDate.of(2026, 3, day).atTime(12, 0),
            transactionHash = "h$id", currency = currency
        )

    @Test
    fun repaymentClearsBilledFirst_otherCurrencyLeftOut_partsAddUpToOutstanding() {
        // Statement closes on the 10th. 4,000 billed (1 Mar), 1,000 + $50 since the close,
        // then 3,000 paid on 12 Mar: the card owes 2,000.
        val txns = listOf(
            tx(1, 4000, 1),
            tx(2, 3000, 12, type = TransactionType.INCOME),
            tx(3, 1000, 15),
            tx(4, 50, 16, currency = "USD"),
        )
        val today = LocalDate.of(2026, 3, 20)

        assertEquals(BigDecimal(1000) to BigDecimal(1000), billedUnbilled(txns, 10, BigDecimal(2000), "INR", today))
        // Paid past the bill: what's left is all unbilled.
        assertEquals(BigDecimal.ZERO to BigDecimal(500), billedUnbilled(txns, 10, BigDecimal(500), "INR", today))
    }
}
