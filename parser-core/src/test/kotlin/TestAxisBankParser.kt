package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.ParsedAvailableCredit
import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.test.ExpectedTransaction
import com.pennywiseai.parser.core.test.ParserTestCase
import com.pennywiseai.parser.core.test.ParserTestUtils
import org.junit.jupiter.api.*
import java.math.BigDecimal

class AxisBankParserTest {
    @TestFactory
    fun `Axis requires an explicit INR availability field in a recognised card spend`(): List<DynamicTest> {
        val card = "Spent USD 20 using Axis Bank Credit Card no. XX1234 on 01-01-30 10:00:00 IST at TEST SHOP."
        val expected = ExpectedTransaction(
            amount = BigDecimal("20"), currency = "USD", type = TransactionType.CREDIT,
            accountLast4 = "1234", expectNullReportedAvailableCredit = true
        )
        val fields = listOf(
            "bare limit" to "Credit Limit: INR 1,500.00. Not you?",
            "wrong currency" to "Avl Lmt: USD 1,500.00. Not you?",
            "ambiguous currency" to "Avl Lmt: INR 1,500.00 USD. Not you?",
            "unverified grouping" to "Avl Lmt: INR 1,50.00. Not you?",
            "multiple labeled amounts" to "Avl Limit: INR 1,500.00. Avl Lmt INR 2,000.00."
        )
        return ParserTestUtils.runTestSuite(AxisBankParser(), fields.map { (name, field) ->
            ParserTestCase(name, "$card $field", "AX-AXISBK-S", expected)
        })
    }

    @TestFactory
    fun `test Axis Bank Parser comprehensive test suite`(): List<DynamicTest> {
        val parser = AxisBankParser()

        ParserTestUtils.printTestHeader(
            parserName = "Axis Bank",
            bankName = parser.getBankName(),
            currency = parser.getCurrency()
        )

        val testCases = listOf(
            // Credit card "Spent" transactions
            ParserTestCase(
                name = "Credit Card Spent - Swiggy",
                message = """Spent INR 131
Axis Bank Card no. XX0818
05-10-25 09:43:27 IST
Swiggy Limi
Avl Limit: INR 217162.72
Not you? SMS BLOCK 0818 to 919951860002""",
                sender = "AX-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("131"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.CREDIT,
                    merchant = "Swiggy",
                    accountLast4 = "0818",
                    isFromCard = true,
                    creditLimit = BigDecimal("217162.72"),
                    reportedAvailableCredit = ParsedAvailableCredit(BigDecimal("217162.72"), "INR")
                )
            ),

            ParserTestCase(
                name = "Credit Card Spent - Amazon",
                message = """Spent INR 1299.00
Axis Bank Card no. XX5678
12-10-25 14:30:15 IST
Amazon Pay
Avl Limit: INR 50000.00
Not you? SMS BLOCK 5678 to 919951860002""",
                sender = "AX-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("1299.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.CREDIT,
                    merchant = "Amazon",
                    accountLast4 = "5678",
                    isFromCard = true,
                    creditLimit = BigDecimal("50000.00")
                )
            ),

            ParserTestCase(
                name = "Credit Card Spent - Avenue Supermarts (format 2)",
                message = """Spent
Card no. XX7441
INR 562
01-09-25 12:04:18
AVENUE SUPE
Avl Lmt INR 5120.87
SMS BLOCK 7441 to 919951860002, if not you - Axis Bank""",
                sender = "CP-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("562"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.CREDIT,
                    merchant = "AVENUE",  // cleanMerchantName converts ALL_CAPS -> Proper Case, but single words stay uppercase
                    accountLast4 = "7441",
                    isFromCard = true,
                    creditLimit = BigDecimal("5120.87"),
                    reportedAvailableCredit = ParsedAvailableCredit(BigDecimal("5120.87"), "INR")
                )
            ),

            ParserTestCase(
                name = "Credit Card Spent - Blinkit (Format 1 with IST)",
                message = """Spent INR 174
Axis Bank Card no. XX7441
13-09-25 21:35:56 IST
Blinkit
Avl Limit: INR 6652.78
Not you? SMS BLOCK 7441 to 919951860002""",
                sender = "JX-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("174"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.CREDIT,
                    merchant = "Blinkit",
                    accountLast4 = "7441",
                    isFromCard = true,
                    creditLimit = BigDecimal("6652.78")
                )
            ),

            ParserTestCase(
                name = "Credit Card Spent - Blinkit (Format 2 without IST)",
                message = """Spent
Card no. XX7441
INR 207
01-09-25 14:10:35
Blinkit
Avl Lmt INR 4632.87
SMS BLOCK 7441 to 919951860002, if not you - Axis Bank""",
                sender = "AX-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("207"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.CREDIT,
                    merchant = "Blinkit",
                    accountLast4 = "7441",
                    isFromCard = true,
                    creditLimit = BigDecimal("4632.87")
                )
            ),

            // Format 3: merchant follows "IST at" and ends with a period
            ParserTestCase(
                name = "Credit Card Spent - Swiggy (Format 3 with IST at)",
                message = "Spent INR 623 \nusing Axis Bank Credit Card no. XX1234 on 24-10-26 17:31:29 IST at \nSWIGGY FOOD. \nAvl limit: INR 50376.49. Not you? SMS BLOCK 1234 to +919951860002.",
                sender = "AX-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("623"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.CREDIT,
                    merchant = "SWIGGY FOOD",
                    accountLast4 = "1234",
                    isFromCard = true,
                    creditLimit = BigDecimal("50376.49"),
                    reportedAvailableCredit = ParsedAvailableCredit(BigDecimal("50376.49"), "INR")
                )
            ),

            ParserTestCase(
                name = "Credit Card Spent - Blinkit (Format 3 single line)",
                message = "Spent INR 1568 using Axis Bank Credit Card no. XX1234 on 24-10-26 11:07:10 IST at BLINKIT. Avl limit: INR 50999.49. Not you? SMS BLOCK 1234 to +919951860002.",
                sender = "AX-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("1568"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.CREDIT,
                    merchant = "BLINKIT",
                    accountLast4 = "1234",
                    isFromCard = true,
                    creditLimit = BigDecimal("50999.49")
                )
            ),

            ParserTestCase(
                name = "Credit Card Spent - BPCL Petrol",
                message = """Spent INR 500
Axis Bank Card no. XX6018
22-09-25 09:03:41 IST
BPCL ARUNAA
Avl Limit: INR 17131.47
Not you? SMS BLOCK 6018 to 919951860002""",
                sender = "CP-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("500"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.CREDIT,
                    merchant = "BPCL ARUNAA",
                    accountLast4 = "6018",
                    isFromCard = true,
                    creditLimit = BigDecimal("17131.47")
                )
            ),

            ParserTestCase(
                name = "Credit Card Spent - JSK Fuel Station",
                message = """Spent INR 500
Axis Bank Card no. XX6018
13-09-25 13:08:07 IST
JSK FUEL ST
Avl Limit: INR 6826.78
Not you? SMS BLOCK 6018 to 919951860002""",
                sender = "JX-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("500"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.CREDIT,
                    merchant = "JSK FUEL ST",
                    accountLast4 = "6018",
                    isFromCard = true,
                    creditLimit = BigDecimal("6826.78")
                )
            ),

            // ATM withdrawals
            ParserTestCase(
                name = "ATM Withdrawal - Axis Bank Location",
                message = "INR 2000.00 debited from A/c no. XX589034 on AXIS BANK L 04-11-2025 16:06:39 IST. Avl bal: INR 98919.81. Not you? SMS BLOCKCARD XX0192 to +919951860002 - Axis Bank",
                sender = "JD-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("2000.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.EXPENSE,
                    merchant = "ATM",
                    accountLast4 = "9034",
                    balance = BigDecimal("98919.81")
                )
            ),

            // Debit card transactions - Issue #120
            ParserTestCase(
                name = "Debit Card - BURGRILL",
                message = "INR 209.00 debited from A/c no. XXxxxxy on BURGRILL 04-12-2025 13:13:27 IST. Avl bal: INR xxxxxxx. Not you? SMS BLOCKCARD XX0023 to +919951860002 - Axis Bank",
                sender = "JD-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("209.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.EXPENSE,
                    merchant = "BURGRILL",
                    accountLast4 = null
                )
            ),

            ParserTestCase(
                name = "Debit Card - Restaurant",
                message = "INR 1028.00 debited from A/c no. XXxxxxy on RESTAURANT XY 02-12-2025 20:38:23 IST. Avl bal: INR xxxxxxx. Not you? SMS BLOCKCARD XX0023 to +919951860002 - Axis Bank",
                sender = "JD-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("1028.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.EXPENSE,
                    merchant = "RESTAURANT XY",
                    accountLast4 = null
                )
            ),

            ParserTestCase(
                name = "Debit Card - Numeric Account Pattern",
                message = "INR 500.00 debited from A/c no. XX312225 on MERCHANT ABC 02-12-2025 20:38:23 IST. Avl bal: INR 10000.00. Not you? SMS BLOCKCARD XX0023 to +919951860002 - Axis Bank",
                sender = "JD-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("500.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.EXPENSE,
                    merchant = "MERCHANT ABC",
                    accountLast4 = "2225",
                    balance = BigDecimal("10000.00")
                )
            ),

            // The noun form: "Debit INR …" / "Credit INR …" instead of "debited"/"credited".
            ParserTestCase(
                name = "Debit INR noun form - Axis Bank A/c",
                message = "Debit INR 500.00 Axis Bank A/c 1234 05-12-2026 14:30:15 INB/123456789/ABC123. Avl Bal INR 10000.00. Not you? SMS BLOCKCARD XX0023 to +919951860002 - Axis Bank",
                sender = "AD-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("500.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.EXPENSE,
                    accountLast4 = "1234"
                )
            ),

            ParserTestCase(
                name = "Credit INR noun form - Axis Bank A/c",
                message = "Credit INR 250.00 Axis Bank A/c 5678 06-12-2026 09:15:00 INB/987654321/SWIGGY. Avl Bal INR 12500.00. Not you? SMS BLOCKCARD XX0023 to +919951860002 - Axis Bank",
                sender = "JM-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("250.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.INCOME,
                    merchant = "SWIGGY",
                    reference = "987654321",
                    accountLast4 = "5678"
                )
            ),

            // Multiline noun form: the INB narration on its own line names the
            // merchant (last segment). Reached only as the last fallback.
            ParserTestCase(
                name = "Debit INR multiline - INB narration merchant",
                message = """Debit INR 123.00
Axis Bank A/c 123456
12-11-2026 10:30:45
INB/123456789/Test Merchant
WhatsApp BAL to 910000000000
Not You? SMS BLOCKALL CustID to 919951860002""",
                sender = "AD-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("123.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.EXPENSE,
                    merchant = "Test Merchant",
                    reference = "123456789",
                    accountLast4 = "3456"
                )
            ),

            ParserTestCase(
                name = "Credit INR multiline - INB merchant before footer tail",
                message = """Credit INR 250.00
Axis Bank A/c 654321
06-12-2026 09:15:00
INB/987654321/Test Merchant WhatsApp BAL to 910000000000
Not You? SMS BLOCKALL CustID to 919951860002""",
                sender = "JM-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("250.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.INCOME,
                    merchant = "Test Merchant",
                    reference = "987654321",
                    accountLast4 = "4321"
                )
            ),

            // Same last-segment narration on the other rails. UPI/P2M and NEFT
            // reach the fallback; UPI/P2A is already named earlier in the chain.
            ParserTestCase(
                name = "Debit INR multiline - UPI P2M narration merchant",
                message = """Debit INR 123.00
Axis Bank A/c 123456
12-11-2026 10:30:45
UPI/P2M/1234567890124/Test Merchant
WhatsApp BAL to 910000000000
Not You? SMS BLOCKALL CustID to 919951860002""",
                sender = "AD-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("123.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.EXPENSE,
                    merchant = "Test Merchant",
                    reference = "1234567890124",
                    accountLast4 = "3456"
                )
            ),

            ParserTestCase(
                name = "Credit INR multiline - NEFT narration merchant",
                message = """Credit INR 250.00
Axis Bank A/c 654321
06-12-2026 09:15:00
NEFT/P2A/1234567890124/Test Merchant
WhatsApp BAL to 910000000000
Not You? SMS BLOCKALL CustID to 919951860002""",
                sender = "JM-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("250.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.INCOME,
                    merchant = "Test Merchant",
                    reference = "1234567890124",
                    accountLast4 = "4321"
                )
            ),

            // A broker payout in noun form is income, not an investment; a
            // noun-form debit to a broker stays an investment.
            ParserTestCase(
                name = "Credit INR noun form - broker payout is income",
                message = """Credit INR 250.00
Axis Bank A/c 654321
06-12-2026 09:15:00
NEFT/1234567890/Zerodha
WhatsApp BAL to 910000000000
Not You? SMS BLOCKALL CustID to 919951860002""",
                sender = "JM-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("250.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.INCOME,
                    merchant = "Zerodha",
                    reference = "1234567890",
                    accountLast4 = "4321"
                )
            ),

            ParserTestCase(
                name = "Debit INR noun form - broker debit stays investment",
                message = """Debit INR 250.00
Axis Bank A/c 654321
06-12-2026 09:15:00
NEFT/1234567890/Zerodha
WhatsApp BAL to 910000000000
Not You? SMS BLOCKALL CustID to 919951860002""",
                sender = "AD-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("250.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.INVESTMENT,
                    merchant = "Zerodha",
                    reference = "1234567890",
                    accountLast4 = "4321"
                )
            ),

            // NEFT references usually carry the sending bank's letters.
            ParserTestCase(
                name = "Credit INR noun form - NEFT reference with letters",
                message = """Credit INR 250.00
Axis Bank A/c 654321
06-12-2026 09:15:00
NEFT/ABCDN12345678901/Test Merchant
WhatsApp BAL to 910000000000""",
                sender = "JM-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("250.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.INCOME,
                    merchant = "Test Merchant",
                    reference = "ABCDN12345678901",
                    accountLast4 = "4321"
                )
            ),

            // The balance footer contains a slash ("10000/-"): cutting it
            // before the segment split keeps the merchant segment last.
            ParserTestCase(
                name = "Debit INR noun form - INB merchant before balance footer",
                message = """Debit INR 500.00 Axis Bank A/c 1234 05-12-2026 14:30:15
INB/123456789/Test Merchant. Avl Bal INR 10000.00/-. Not you? SMS BLOCKCARD XX0023 to +919951860002 - Axis Bank""",
                sender = "AD-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("500.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.EXPENSE,
                    merchant = "Test Merchant",
                    reference = "123456789",
                    accountLast4 = "1234"
                )
            ),

            // Digits are checked before cleanup drops a trailing "(54)":
            // a digit-bearing segment stays unlabelled, not laundered clean.
            ParserTestCase(
                name = "Debit INR multiline - INB segment with digits is no merchant",
                message = """Debit INR 123.00
Axis Bank A/c 123456
12-11-2026 10:30:45
INB/123456789/Studio (54)
WhatsApp BAL to 910000000000
Not You? SMS BLOCKALL CustID to 919951860002""",
                sender = "AD-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("123.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.EXPENSE,
                    reference = "123456789",
                    accountLast4 = "3456",
                    expectNullMerchant = true
                )
            ),

            // Noun-form P2M reaches the UPI merchant pattern before the
            // fallback: same-line footer text is trimmed there too, and a
            // digit-bearing final segment falls through to no merchant.
            ParserTestCase(
                name = "Debit INR noun form - UPI P2M merchant before footer tail",
                message = """Debit INR 500.00 Axis Bank A/c 1234 05-12-2026 14:30:15
UPI/P2M/1234567890124/Test Merchant WhatsApp BAL to 910000000000 Not You? SMS BLOCKCARD XX0023 to +919951860002 - Axis Bank""",
                sender = "AD-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("500.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.EXPENSE,
                    merchant = "Test Merchant",
                    reference = "1234567890124",
                    accountLast4 = "1234"
                )
            ),

            ParserTestCase(
                name = "Debit INR noun form - UPI P2M code segment is no merchant",
                message = """Debit INR 500.00 Axis Bank A/c 1234 05-12-2026 14:30:15
UPI/P2M/1234567890124/ABC123 Not You? SMS BLOCKCARD XX0023 to +919951860002 - Axis Bank""",
                sender = "AD-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("500.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.EXPENSE,
                    reference = "1234567890124",
                    accountLast4 = "1234",
                    expectNullMerchant = true
                )
            ),

            // A digit-only INB segment is a code, not a merchant: no payee named.
            ParserTestCase(
                name = "Debit INR noun form - digit-only INB segment is no merchant",
                message = "Debit INR 500.00 Axis Bank A/c 1234 05-12-2026 14:30:15 INB/123456789/123456789. Avl Bal INR 10000.00. Not you? SMS BLOCKCARD XX0023 to +919951860002 - Axis Bank",
                sender = "AD-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("500.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.EXPENSE,
                    accountLast4 = "1234",
                    expectNullMerchant = true
                )
            ),

            // A failed noun-form debit moved no money: the shortcut must not
            // admit it (the verb-keyword check rejected this shape before).
            ParserTestCase(
                name = "Debit INR noun form - failed transaction is not a transaction",
                message = "Debit INR 500.00 from Axis Bank A/c XX0000 failed due to insufficient funds. Please try again.",
                sender = "AD-AXISBK-S",
                shouldParse = false
            ),

            ParserTestCase(
                name = "Credit INR noun form - declined transaction is not a transaction",
                message = "Credit INR 500.00 to Axis Bank A/c XX0000 declined. Please try again.",
                sender = "JM-AXISBK-S",
                shouldParse = false
            ),

            // IMPS narration has no payee: the timestamp after "at" must not
            // become the merchant, and the RRN is the reference.
            ParserTestCase(
                name = "IMPS credit - no payee in the message",
                message = """INR 1,500.00 credited to A/c no. XX1234 at 05-11-2026 10:30:45 IST
Ref: IMPS/P2A/510048508040/ABC100/XYZ
For any details, call 1800000000 - Axis Bank""",
                sender = "AD-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("1500.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.INCOME,
                    merchant = "IMPS Credit",
                    reference = "510048508040",
                    accountLast4 = "1234"
                )
            ),
            ParserTestCase(
                name = "IMPS received - labelled as a credit",
                message = """INR 1,500.00 received in A/c no. XX1234
Ref: IMPS/P2A/510048508040/ABC100/XYZ
For any details, call 1800000000 - Axis Bank""",
                sender = "AD-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("1500.00"),
                    currency = "INR",
                    type = com.pennywiseai.parser.core.TransactionType.INCOME,
                    merchant = "IMPS Credit",
                    reference = "510048508040",
                    accountLast4 = "1234"
                )
            )
        )

        val handleCases: List<Pair<String, Boolean>> = listOf(
            "AX-AXISBK-S" to true,
            "JD-AXISBK-S" to true,
            "CP-AXISBK-S" to true,
            "JX-AXISBK-S" to true,
            "AX-AXISBANK-S" to true,
            "AX-AXIS-S" to true,
            "AXISBK" to true,
            "AXISBANK" to true,
            "AXIS" to true,
            "HDFC" to false,
            "SBI" to false,
            "" to false
        )

        val result =
            return ParserTestUtils.runTestSuite(parser, testCases, handleCases, "Axis Bank Parser Tests")
    }

    @TestFactory
    fun `axis autopay debit names the shop`(): List<DynamicTest> = ParserTestUtils.runTestSuite(
        AxisBankParser(),
        listOf(
            ParserTestCase(
                name = "Debited towards",
                message = "Your A/c has been debited towards Google Play for INR 15.00 on 21-08-30. 00000000000000000000000000000000@ptaxis - Axis Bank",
                sender = "VM-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("15.00"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    merchant = "Google Play"
                )
            )
        ),
        emptyList(),
        "Axis Bank autopay"
    )

    @TestFactory
    fun `axis card surplus is counted once`(): List<DynamicTest> = ParserTestUtils.runTestSuite(
        AxisBankParser(),
        listOf(
            ParserTestCase(
                name = "Credit balance notice - nothing moved yet",
                message = "Your Axis Bank Credit Card no. XX1234 has a credit balance of INR 10/-. The amount will be credited to your Savings Account if not used within 7 days.",
                sender = "AD-AXISBK-S",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Cashback on the card - income",
                message = "Congratulations! INR 15 cashback has been credited to your Axis Bank Credit Card no. XX1234 for NOV'30 spends.",
                sender = "AX-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("15"),
                    currency = "INR",
                    type = TransactionType.INCOME,
                    accountLast4 = "1234",
                    isFromCard = true
                )
            ),
            ParserTestCase(
                name = "Surplus paid out to the savings account - transfer",
                message = "Excess amount of INR 1,025/- on your Axis Bank Credit Card no. XX1234 has been credited to A/c no. XX5678.",
                sender = "AD-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("1025"),
                    currency = "INR",
                    type = TransactionType.TRANSFER,
                    merchant = "Credit Card Refund",
                    accountLast4 = "1234",
                    fromAccount = "1234",
                    toAccount = "5678",
                    isFromCard = true
                )
            ),
            ParserTestCase(
                name = "Surplus paid out, digits fully masked",
                message = "Excess amount of INR 25.50 on your Axis Bank Credit Card no. XXXXXX has been credited to A/c no. XXXX.",
                sender = "AD-AXISBK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("25.50"),
                    currency = "INR",
                    type = TransactionType.TRANSFER,
                    expectNullAccountLast4 = true
                )
            )
        ),
        emptyList(),
        "Axis Bank card surplus"
    )
}
