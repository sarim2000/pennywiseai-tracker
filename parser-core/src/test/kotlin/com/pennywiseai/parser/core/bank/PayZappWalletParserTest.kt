package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.test.ExpectedTransaction
import com.pennywiseai.parser.core.test.ParserTestCase
import com.pennywiseai.parser.core.test.ParserTestUtils
import com.pennywiseai.parser.core.test.SimpleTestCase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.math.BigDecimal

class PayZappWalletParserTest {

    private val credit = "Rs.40000\ncredited to your PayZapp Wallet\nOn 03-12-2026 09:45:50\nBal:Rs.40000\nNot you? Report:https://example.com/r -HDFC Bank"
    private val debit = "Rs.8500 Deducted\nFrom PayZapp Wallet\nOn 04-12-2026 19:49:34\nBal: Rs.4136.18\nNot you? Report:\nhttps://example.com/r or SMS BLOCKPZW to 5676712"

    private val creditExpected = ExpectedTransaction(
        amount = BigDecimal("40000"),
        currency = "INR",
        type = TransactionType.INCOME,
        balance = BigDecimal("40000"),
        isMobileWallet = true,
        expectNullAccountLast4 = true,
        expectNullMerchant = true
    )
    private val debitExpected = ExpectedTransaction(
        amount = BigDecimal("8500"),
        currency = "INR",
        type = TransactionType.EXPENSE,
        balance = BigDecimal("4136.18"),
        isMobileWallet = true,
        expectNullAccountLast4 = true,
        expectNullMerchant = true
    )

    @TestFactory
    fun `PayZapp wallet parser`(): List<DynamicTest> {
        val cases = listOf(
            ParserTestCase("Wallet credit from PAYZAP sender", credit, "AX-PAYZAP-S", creditExpected),
            ParserTestCase("Wallet debit from PAYZAP sender", debit, "VM-PAYZAP-P", debitExpected),
            ParserTestCase("Wallet credit from HDFC sender", credit, "JM-HDFCBK-S", creditExpected),
            ParserTestCase("Wallet debit from HDFC sender", debit, "AX-HDFCBN-S", debitExpected),
            ParserTestCase(
                name = "Bank account top-up of the wallet is not a wallet movement",
                message = "Sent Rs.500.00 From HDFC Bank A/C *1234 To PayZapp Wallet On 04/12/26 Ref 123456789012",
                sender = "AX-HDFCBK-S",
                shouldParse = false
            )
        )
        val handleCases = listOf(
            "AX-PAYZAP-S" to true,
            "AD-PAYZAP-P" to true,
            "JM-HDFCBN-S" to true,
            "JD-PHONPE-S" to false,
            "UNKNOWN" to false
        )
        return ParserTestUtils.runTestSuite(parser = PayZappWalletParser(), testCases = cases, handleCases = handleCases, suiteName = "PayZapp Wallet Parser")
    }

    @TestFactory
    fun `factory sends PAYZAP senders to the wallet and keeps HDFC first`(): List<DynamicTest> =
        ParserTestUtils.runFactoryTestSuite(
            listOf(
                SimpleTestCase("PayZapp Wallet", "AX-PAYZAP-S", "INR", credit, creditExpected),
                SimpleTestCase(
                    "HDFC Bank", "VM-HDFCBK-S", "INR",
                    "Sent Rs.15000.00 From HDFC Bank A/C *1234 To TEST MERCHANT PVT LTD On 01/01/26 Ref 567890567890 Not You? Call 18005556789/SMS BLOCK UPI to 7305556789",
                    ExpectedTransaction(
                        amount = BigDecimal("15000.00"),
                        currency = "INR",
                        type = TransactionType.EXPENSE,
                        accountLast4 = "1234",
                        merchant = "TEST MERCHANT"
                    )
                )
            ),
            "PayZapp factory routing"
        )

    @TestFactory
    fun `content dispatch books HDFC-sender wallet SMS to the wallet`(): List<DynamicTest> =
        listOf("JM-HDFCBK-S" to credit, "AX-HDFCBN-S" to debit).map { (sender, body) ->
            DynamicTest.dynamicTest("$sender wallet body") {
                val parsed = BankParserFactory.parse(body, sender, 0L)!!
                assertEquals("PayZapp Wallet", parsed.bankName)
                assertEquals(true, parsed.isMobileWallet)
            }
        }

    @org.junit.jupiter.api.Test
    fun `a bare HDFC sender's wallet SMS still reaches the wallet`() {
        val body = "Rs.8500 Deducted\nFrom PayZapp Wallet\nOn 04-12-2026 19:49:34\nBal: Rs.4136.18"
        org.junit.jupiter.api.Assertions.assertEquals(
            "PayZapp Wallet",
            BankParserFactory.parse(body, "HDFCBK", 0L)?.bankName
        )
    }
}
