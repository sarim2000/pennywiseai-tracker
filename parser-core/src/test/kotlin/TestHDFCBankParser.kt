package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.test.ExpectedTransaction
import com.pennywiseai.parser.core.test.ParserTestCase
import com.pennywiseai.parser.core.test.ParserTestUtils
import com.pennywiseai.parser.core.test.SimpleTestCase
import org.junit.jupiter.api.*
import java.math.BigDecimal

class HDFCBankParserTest {
    @TestFactory
    fun `test HDFC Bank Parser comprehensive test suite`(): List<DynamicTest> {
        val parser = HDFCBankParser()

        ParserTestUtils.printTestHeader(
            parserName = "HDFC Bank",
            bankName = parser.getBankName(),
            currency = parser.getCurrency()
        )

        val testCases = listOf(
            ParserTestCase(
                name = "UPI credit alert email names the sender",
                message = "Dear Customer,\n\nGreetings from HDFC Bank!\n\nWe're writing to inform you that Rs.2,775.00 has been successfully credited to your HDFC Bank account ending in 1234.\n\nTransaction Details: \na. Date: 24-09-26 \nb. Sender: TEST PERSON (VPA: test.person@okexample) \nc. UPI Reference No.: 100000000202 \n\nNeed Help?",
                sender = "HDFC EMAIL",
                expected = ExpectedTransaction(
                    amount = BigDecimal("2775.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.INCOME,
                    merchant = "TEST PERSON",
                    reference = "100000000202",
                    accountLast4 = "1234"
                )
            ),
            // Bill Alert - should NOT parse as transaction
            ParserTestCase(
                name = "SmartEMI offer naming a past spend - Should Not Parse",
                message = "More spends, smaller payments. Convert Rs.3619 spent on your HDFC Bank Credit Card ending xx0000 to SmartEMI: https://example.com/a T&C",
                sender = "AX-HDFCBN-P",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Bill Alert Notification - Should Not Parse",
                message = """New Bill Alert:
Your XUBA00000TST1A Bill 1234567890 of Rs.1500.00 is due on 15-Jan-2026. To pay, login to HDFC Bank Net/Mobile Banking>BillPay
T&C. Ignore if paid""",
                sender = "CP-HDFCBK-S",
                shouldParse = false
            ),

            // NACH Mandate processing notification - should NOT parse as transaction
            ParserTestCase(
                name = "NACH Mandate Received for Processing - Should Not Parse",
                message = "Auto Pay HDFC Bank NACH Mandate : Rs. 100000.00 UMRN:HDFC7031703262015557 To:NationalSecuritiesClearin Freq ADHO received today for processing.",
                sender = "VM-HDFCBK-S",
                shouldParse = false
            ),

            // Actual transaction examples that SHOULD parse
            ParserTestCase(
                name = "Credit card spend - merchant containing On",
                message = "Spent Rs.572.25 On HDFC Bank Card 0000 At ..GAME ON On 2026-11-22:08:26:20.Not You? To Block+Reissue Call 0000000000/SMS BLOCK CC 0000 to 0000000000",
                sender = "AD-HDFCBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("572.25"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.CREDIT,
                    merchant = "GAME ON"
                )
            ),
            ParserTestCase(
                name = "Credit card spend - dot-padded merchant",
                message = "Spent Rs.572.25 On HDFC Bank Card 0000 At ..SAMPLE CAFE HOUSE On 2026-11-22:08:26:20.Not You? To Block+Reissue Call 0000000000/SMS BLOCK CC 0000 to 0000000000",
                sender = "AD-HDFCBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("572.25"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.CREDIT,
                    merchant = "SAMPLE CAFE HOUSE"
                )
            ),
            ParserTestCase(
                name = "Credit card spend - truncated merchant ending in underscore",
                message = "Spent Rs.572.25 On HDFC Bank Card 0000 At ..SAMPLE CAFE HOU_ On 2026-11-22:08:26:20.Not You? To Block+Reissue Call 0000000000/SMS BLOCK CC 0000 to 0000000000",
                sender = "AD-HDFCBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("572.25"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.CREDIT,
                    merchant = "SAMPLE CAFE HOU"
                )
            ),
            ParserTestCase(
                name = "UPI Debit Transaction",
                message = "Rs.500.00 debited from A/c XX1234 on 20-Oct-25 to merchant@upi (UPI Ref No 123456789012)",
                sender = "CP-HDFCBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("500.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.EXPENSE,
                    accountLast4 = "1234",
                    reference = "123456789012"
                )
            ),

            ParserTestCase(
                name = "Sent from A/C with asterisk mask",
                message = "Sent Rs.15000.00 From HDFC Bank A/C *1234 To TEST MERCHANT PVT LTD On 01/01/26 Ref 567890567890 Not You? Call 18005556789/SMS BLOCK UPI to 7305556789",
                sender = "HDFCBK",
                expected = ExpectedTransaction(
                    amount = BigDecimal("15000.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.EXPENSE,
                    accountLast4 = "1234",
                    merchant = "TEST MERCHANT"
                )
            ),

            // #1801: "sip" and "kite" inside a payee's name are not investments
            ParserTestCase(
                name = "Sent to a payee whose name contains sip - Expense",
                message = "Sent Rs.450.00 From HDFC Bank A/C *1234 To GOSSIP CAFE On 12/12/26 Ref 567890567890 Not You? Call 18005556789/SMS BLOCK UPI to 7305556789",
                sender = "HDFCBK",
                expected = ExpectedTransaction(
                    amount = BigDecimal("450.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.EXPENSE,
                    accountLast4 = "1234",
                    merchant = "GOSSIP CAFE"
                )
            ),
            ParserTestCase(
                name = "UPI debit to a handle containing kite - Expense",
                message = "Rs.500.00 debited from A/c XX1234 on 20-Oct-25 to testkitepayee@okaxis (UPI Ref No 123456789012)",
                sender = "CP-HDFCBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("500.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.EXPENSE,
                    accountLast4 = "1234",
                    reference = "123456789012"
                )
            ),

            // PayZapp Wallet spends (#1136) are left to PayZappWalletParser, the wallet's own account (#1678)
            ParserTestCase(
                name = "PayZapp Wallet deduction is left to the wallet parser",
                message = "Rs.50 Deducted\nFrom PayZapp Wallet\nOn 05-11-2026 10:19:24\nBal: Rs.120.00\nNot you? Report:\nhttps://1.hdfc.bank.in/HDFCBK/s/9 or SMS BLOCKXXW to 5676712",
                sender = "VM-HDFCBK-S",
                shouldParse = false
            ),

            // NEFT deposit (salary/income)
            ParserTestCase(
                name = "NEFT Credit Deposit - Income",
                message = "Update! INR 1.00 deposited in HDFC Bank A/c XX9999 on 30-MAR-26 for NEFT Cr-CITI0100000-ACME TECHNOLOGIES-PERSON NAME-CITIN99999999999.Avl bal INR 8.00. Cheque deposits in A/C are subject to clearing",
                sender = "CP-HDFCBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("1.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.INCOME,
                    accountLast4 = "9999",
                    merchant = "ACME TECHNOLOGIES",
                    balance = BigDecimal("8.00")
                )
            ),

            // Credit-card refund — incoming credit to the card. Reported via
            // TODO.md: parser was dropping these silently because the message
            // lacks the standard "debited/credited/spent/..." keywords.
            ParserTestCase(
                name = "Credit Card Refund Initiated - Income",
                message = "Refund initiated: Amt: Rs.34274.66 on HDFC Bank Credit Card 1111. To receive your Refund,please update your Bank details: TnC.",
                sender = "VM-HDFCBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("34274.66"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.INCOME,
                    accountLast4 = "1111",
                    // "To receive your Refund" is not a payee.
                    expectNullMerchant = true
                )
            ),

            // Credit-card transaction reversal — money returns to the card, so it
            // reduces outstanding (INCOME). Like the refund above, the message has
            // none of the standard debit/credit keywords. (#698)
            ParserTestCase(
                name = "Credit Card Transaction Reversed - Income",
                message = "Transaction Reversed!On HDFC Bank CREDIT Card xx5555 Amt: Rs.862.16 By AMAZON                000 On 2026-08-21:05:20:26",
                sender = "VM-HDFCBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("862.16"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.INCOME,
                    merchant = "AMAZON",
                    accountLast4 = "5555"
                )
            ),

            ParserTestCase(
                name = "NetBanking Payment Successful - Expense",
                message = "Payment Successful! Rs. 12345.67 from A/c ****4321 to ACMEPAYMENTS via HDFC Bank NetBanking. Not you?Call 18002586161",
                sender = "VM-HDFCBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("12345.67"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.EXPENSE,
                    accountLast4 = "4321",
                    merchant = "ACMEPAYMENTS"
                )
            ),

            ParserTestCase(
                name = "Pixel Play Credit Card UPI - decimal amount",
                message = "A transaction of Rs. 2,379.11 was made using your HDFC Bank Pixel Play Credit Card at credpay.redbus@axis via UPI 000000000000 on 16/11/26 at 21:37. Not you? Block your Card: https://example.invalid/b or SMS BLOCKPCC 0000 to 1800000000",
                sender = "JM-HDFC-BK",
                expected = ExpectedTransaction(
                    amount = BigDecimal("2379.11"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.CREDIT,
                    merchant = "credpay.redbus",
                    accountLast4 = "0000"
                )
            ),

            ParserTestCase(
                name = "Pixel Play Credit Card UPI - whole amount",
                message = "A transaction of Rs. 2,222 was made using your HDFC Bank Pixel Play Credit Card at credpay.redbus@axis via UPI 000000000000 on 16/11/26 at 21:37. Not you? Block your Card: https://example.invalid/b or SMS BLOCKPCC 0000 to 1800000000",
                sender = "JM-HDFC-BK",
                expected = ExpectedTransaction(
                    amount = BigDecimal("2222"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.CREDIT,
                    merchant = "credpay.redbus",
                    accountLast4 = "0000"
                )
            ),
            ParserTestCase(
                name = "Pixel Play Credit Card UPI - numeric VPA keeps merchant",
                message = "A transaction of Rs. 2,222 was made using your HDFC Bank Pixel Play Credit Card at 0000000000@axis via UPI 000000000000 on 16/11/26 at 21:37. Not you? Block your Card: https://example.invalid/b or SMS BLOCKPCC 0000 to 1800000000",
                sender = "JM-HDFC-BK",
                expected = ExpectedTransaction(
                    amount = BigDecimal("2222"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.CREDIT,
                    merchant = "0000000000",
                    accountLast4 = "0000"
                )
            ),

            ParserTestCase(
                name = "Pixel Play non-transaction card-block message - Should Not Parse",
                message = "Block your HDFC Bank Pixel Play Credit Card for transactions above Rs. 5,000.00? SMS BLOCKPCC 0000 to 1800000000",
                sender = "JM-HDFC-BK",
                shouldParse = false
            )
        )

        val handleCases: List<Pair<String, Boolean>> = listOf(
            "CP-HDFCBK-S" to true,
            "AX-HDFCBK-S" to true,
            "JM-HDFCBK-S" to true,
            "JM-HDFC-BK" to true,
            "HDFCBANK" to true,
            "SBI" to false,
            "" to false
        )

        return ParserTestUtils.runTestSuite(parser, testCases, handleCases, "HDFC Bank Parser Tests")
    }

    @TestFactory
    fun `factory routes Pixel Play UPI alerts to HDFC`(): List<DynamicTest> =
        ParserTestUtils.runFactoryTestSuite(
            listOf(
                SimpleTestCase(
                    bankName = "HDFC Bank",
                    sender = "JM-HDFC-BK",
                    currency = "INR",
                    message = "A transaction of Rs. 2,222 was made using your HDFC Bank Pixel Play Credit Card at credpay.redbus@axis via UPI 000000000000 on 16/11/26 at 21:37. Not you? Block your Card: https://example.invalid/b or SMS BLOCKPCC 0000 to 1800000000",
                    expected = ExpectedTransaction(
                        amount = BigDecimal("2222"),
                        currency = "INR",
                        type = com.pennywiseai.parser.core.TransactionType.CREDIT,
                        merchant = "credpay.redbus"
                    )
                )
            ),
            "HDFC Pixel Play Factory Tests"
        )

    @Test
    fun `daily balance email is a balance update, not a transaction`() {
        val parser = HDFCBankParser()
        val email = "Dear Customer,\n\nGreetings from HDFC Bank!\n\nThe available balance in your account ending XX1234 is Rs. INR 12,34,567.89 as of 18-DEC-26.\n\nThe balance in the account does not include the uncleared cheque amount, if any."
        Assertions.assertNull(parser.parse(email, "HDFC EMAIL", 0L))
        val info = parser.parseBalanceUpdate(email)
        Assertions.assertEquals(BigDecimal("1234567.89"), info?.balance)
        Assertions.assertEquals("1234", info?.accountLast4)
        Assertions.assertEquals(kotlinx.datetime.LocalDateTime(2026, 12, 18, 23, 59, 59), info?.asOfDate)
        val older = parser.parseBalanceUpdate("Dear Customer, Greetings from HDFC Bank! Available balance in your account ending XX1234 is Rs. INR 21401.52 as on 24-NOV-26.")
        Assertions.assertEquals(BigDecimal("21401.52"), older?.balance)
        Assertions.assertEquals(kotlinx.datetime.LocalDateTime(2026, 11, 24, 23, 59, 59), older?.asOfDate)
    }

    @TestFactory
    fun `hdfc deposits name interest and the paying company`(): List<DynamicTest> = ParserTestUtils.runTestSuite(
        HDFCBankParser(),
        listOf(
            ParserTestCase(
                name = "Interest",
                message = "Update! INR 13,460.00 deposited in HDFC Bank A/c XX1111 on 30-JUN-30 for Interest paid till 30-JUN-2030.Avl bal INR 20,580.25. Cheque deposits in A/C are subject to clearing",
                sender = "JM-HDFCBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("13460.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.INCOME,
                    merchant = "Interest",
                    accountLast4 = "1111",
                    balance = BigDecimal("20580.25")
                )
            ),
            ParserTestCase(
                name = "Fund transfer from a broker",
                message = "Update! INR 10,000.00 deposited in HDFC Bank A/c XX1111 on 16-OCT-30 for FT- TESTREF0001-BSE-XXXXXXXXXX1111 - TEST BROKER PVT LTD DSCNB A/C -.Avl bal INR 11,653.89. Cheque deposits in A/C are subject to clearing",
                sender = "VM-HDFCBK",
                expected = ExpectedTransaction(
                    amount = BigDecimal("10000.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.INCOME,
                    merchant = "TEST BROKER",
                    accountLast4 = "1111",
                    balance = BigDecimal("11653.89")
                )
            )
        ),
        emptyList(),
        "HDFC Bank deposits"
    )
}
