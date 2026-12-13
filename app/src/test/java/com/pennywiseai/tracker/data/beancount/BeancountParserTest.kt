package com.pennywiseai.tracker.data.beancount

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

class BeancountParserTest {

    private val parser = BeancountParser()

    @Test
    fun testParseSimpleTransaction() {
        val beancountText = """
            ; A sample comment
            2026-11-20 * "Swiggy" "Food & Dining" #Needs #Dinner
                Expenses:Needs:FoodDrink  450.50 INR
                Assets:Bank:HDFC:1234    -450.50 INR
        """.trimIndent()

        val ledger = parser.parse(beancountText)
        assertEquals(1, ledger.transactions.size)

        val tx = ledger.transactions[0]
        assertEquals(LocalDate.of(2026, 11, 20), tx.date)
        assertEquals("*", tx.flag)
        assertEquals("Swiggy", tx.payee)
        assertEquals("Food & Dining", tx.narration)
        assertTrue(tx.tags.contains("Needs"))
        assertTrue(tx.tags.contains("Dinner"))

        assertEquals(2, tx.postings.size)
        assertEquals("Expenses:Needs:FoodDrink", tx.postings[0].account)
        assertEquals(BigDecimal("450.50"), tx.postings[0].amount)
        assertEquals("INR", tx.postings[0].currency)

        assertEquals("Assets:Bank:HDFC:1234", tx.postings[1].account)
        assertEquals(BigDecimal("-450.50"), tx.postings[1].amount)
    }

    @Test
    fun testParseLinkedRefundTransactionWithMetadata() {
        val beancountText = """
            2026-11-15 * "Decathlon" "Sports Gear" ^pw-1042
                id: "1042"
                networkReferenceId: "123456789012"
                note: "Bought running shoes"
                placeLat: "18.5204"
                placeLon: "73.8567"
                Expenses:Needs:Shopping     700.00 INR
                Assets:Receivables:Pending  300.00 INR
                Assets:Bank:HDFC:1234     -1000.00 INR

            2026-11-18 * "Decathlon Refund" "Return" ^pw-1042
                Assets:Bank:HDFC:1234       300.00 INR
                Assets:Receivables:Pending -300.00 INR
        """.trimIndent()

        val ledger = parser.parse(beancountText)
        assertEquals(2, ledger.transactions.size)

        val parent = ledger.transactions[0]
        assertEquals("1042", parent.metadata["id"])
        assertEquals("123456789012", parent.metadata["networkReferenceId"])
        assertEquals("Bought running shoes", parent.metadata["note"])
        assertEquals("18.5204", parent.metadata["placeLat"])
        assertEquals("73.8567", parent.metadata["placeLon"])
        assertTrue(parent.links.contains("pw-1042"))
        assertEquals(3, parent.postings.size)

        val child = ledger.transactions[1]
        assertTrue(child.links.contains("pw-1042"))
        assertEquals(2, child.postings.size)
    }

    @Test
    fun testParseBalanceAssertion() {
        val beancountText = """
            2026-11-20 balance Assets:Bank:HDFC:1234  15000.00 INR
            2026-11-20 balance Liabilities:CreditCard:SBI:5678  -2500.00 INR
        """.trimIndent()

        val ledger = parser.parse(beancountText)
        assertEquals(2, ledger.balances.size)

        val b1 = ledger.balances[0]
        assertEquals("Assets:Bank:HDFC:1234", b1.account)
        assertEquals(BigDecimal("15000.00"), b1.amount)
        assertEquals("INR", b1.currency)

        val b2 = ledger.balances[1]
        assertEquals("Liabilities:CreditCard:SBI:5678", b2.account)
        assertEquals(BigDecimal("-2500.00"), b2.amount)
    }

    @Test
    fun testParseEventAndCustomDirectivesIgnoredSafely() {
        val beancountText = """
            2026-11-20 event "comment" "Some note here"
                import_uuid: "abc-123-EVENT"

            2026-11-20 * "Merchant" "Food"
                Expenses:FoodDrink  100.00 INR
                Assets:Bank:HDFC   -100.00 INR
        """.trimIndent()

        val ledger = parser.parse(beancountText)
        assertEquals(1, ledger.transactions.size)
        assertEquals("Merchant", ledger.transactions[0].payee)
    }
}
