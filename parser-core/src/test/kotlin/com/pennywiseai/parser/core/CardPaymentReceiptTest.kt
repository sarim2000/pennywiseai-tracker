package com.pennywiseai.parser.core

import com.pennywiseai.parser.core.bank.BankParserFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.math.BigDecimal

/** A card's "payment received" SMS says which card was paid, and still isn't a transaction (#1888). */
class CardPaymentReceiptTest {
    private fun receipt(bank: String, card: String?, amount: String) = CardPaymentReceipt(bank, card, BigDecimal(amount), "INR")

    @TestFactory
    fun `reads each known card's receipt`(): List<DynamicTest> = listOf(
        Triple(
            "AD-ICICIT-S",
            "Payment of Rs 26,266.00 has been received on your ICICI Bank Credit Card XX9006 through Bharat Bill Payment System on 06-DEC-25.",
            receipt("ICICI Bank", "9006", "26266.00")
        ),
        Triple(
            "VA-PNBCCD-S",
            "Thank you Rs.668.79/- has been received as payment towards your PNB credit card  XX1234 via Online Payment. Your available credit limit is Rs.50000. - PNB",
            receipt("Punjab National Bank", "1234", "668.79")
        ),
        Triple(
            "VM-BOBCRD-S",
            "Payment of Rs 1317.80 received for your BOBCARD ending 2844 on 2026-06-17. Visit bobcard app: bobcard.io/App or online card account at https://www.bobcard.co.in/ for details.",
            receipt("Bank of Baroda", "2844", "1317.80")
        ),
        Triple(
            "JK-SLCBNK-T",
            "Repayment of Rs.2,418 received for the slice credit card. The amount has been credited to your card account - slice",
            receipt("Slice", null, "2418")
        ),
        Triple(
            "BSF",
            "Credit Card Payment\nSAR 1000.10\nCredit Card *9999\nAccount Number *1234\nBalance 15000.87\nOn 01-01-2027 16:00:00",
            receipt("Banque Saudi Fransi", "9999", "1000.10").copy(currency = "SAR")
        ),
    ).map { (sender, message, expected) ->
        DynamicTest.dynamicTest(expected.bankName) {
            assertEquals(expected, CardPaymentReceipt.parse(sender, message))
            assertNull(BankParserFactory.getParsers(sender).firstNotNullOfOrNull { it.parse(message, sender, 0L) })
        }
    }

    @Test
    fun `other card messages and other senders are not receipts`() {
        assertNull(CardPaymentReceipt.parse("AX-SLCBNK-S", "Your repayment of Rs.1,250 has failed. Please try again - slice"))
        assertNull(CardPaymentReceipt.parse("VM-PNBSMS-S", "Ac XX1111 debited with Rs.270.00 on 05-10-2026 towards PNB credit card payment. Avl Bal Rs.5000.00 -PNB"))
        assertNull(CardPaymentReceipt.parse("AX-CANBNK-S", "Payment of Rs 26,266.00 has been received on your ICICI Bank Credit Card XX9006"))
    }
}
