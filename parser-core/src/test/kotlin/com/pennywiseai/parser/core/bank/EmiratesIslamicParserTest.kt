package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.ParsedAvailableCredit
import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.test.ExpectedTransaction
import com.pennywiseai.parser.core.test.ParserTestCase
import com.pennywiseai.parser.core.test.ParserTestUtils
import com.pennywiseai.parser.core.test.SimpleTestCase
import org.junit.jupiter.api.*
import java.math.BigDecimal

class EmiratesIslamicParserTest {

    private val parser = EmiratesIslamicParser()

    @TestFactory
    fun `emirates islamic parser handles all sample types`(): List<DynamicTest> {
        val cases = listOf(
            // Sample 1: Debit Card Purchase
            ParserTestCase(
                name = "Debit Card Purchase",
                message = """
                    Debit Card Purchase
                    Card Ending: 1111
                    At: talabat.com, DUBAI
                    Amount: AED 12.34
                    Date: 21/12/2024 20:18
                    Available Balance: AED 12,123.12
                """.trimIndent(),
                sender = "EI SMS",
                expected = ExpectedTransaction(
                    amount = BigDecimal("12.34"),
                    currency = "AED",
                    type = TransactionType.EXPENSE,
                    merchant = "talabat.com, DUBAI",
                    accountLast4 = "1111",
                    balance = BigDecimal("12123.12")
                )
            ),
            // The merchant's own numbers aren't the amount, nor ".COM" the currency
            ParserTestCase(
                name = "Number in the merchant name",
                message = "Debit Card Purchase\nCard Ending: 1111\nAt: EMARAT 7150 AL REEM, DUBAI\nAmount: AED 123.45\nDate: 10/01/2030, 19:49\nAvailable Balance: AED 12,345.67",
                sender = "EI SMS",
                expected = ExpectedTransaction(
                    amount = BigDecimal("123.45"),
                    currency = "AED",
                    type = TransactionType.EXPENSE,
                    merchant = "EMARAT 7150 AL REEM, DUBAI",
                    accountLast4 = "1111",
                    balance = BigDecimal("12345.67")
                )
            ),
            ParserTestCase(
                name = "Merchant name with .COM and a number",
                message = "Debit Card Purchase\nCard Ending: 1111\nAt: STEAMGAMES.COM 4259522, 912-1844160\nAmount: AED 12.34\nDate: 10/01/2030, 19:49\nAvailable Balance: AED 12,345.67",
                sender = "EI SMS",
                expected = ExpectedTransaction(
                    amount = BigDecimal("12.34"),
                    currency = "AED",
                    type = TransactionType.EXPENSE,
                    merchant = "STEAMGAMES.COM 4259522, 912-1844160",
                    accountLast4 = "1111",
                    balance = BigDecimal("12345.67")
                )
            ),
            // Sample 2: Telegraphic Transfer Deducted (outgoing) -> EXPENSE
            ParserTestCase(
                name = "Telegraphic Transfer Deducted",
                message = "Telegraphic Transfer Deducted From Account: 123XXX12XXX12  Amount: AED 12.00 Date: 21/12/2024 20:18 Available Balance: AED 12,123.12",
                sender = "EI SMS",
                expected = ExpectedTransaction(
                    amount = BigDecimal("12.00"),
                    currency = "AED",
                    type = TransactionType.EXPENSE,
                    accountLast4 = "1212",
                    balance = BigDecimal("12123.12")
                )
            ),
            // Sample 3: Payment towards Credit Card (money leaving account) -> EXPENSE
            ParserTestCase(
                name = "Payment towards Credit Card",
                message = """
                    Payment towards Credit Card
                    From Account: 12345XXXXX123
                    Amount: AED 1,123.12
                    Date: 21/12/2024 12:34
                    Available Balance: AED 12,123.12
                """.trimIndent(),
                sender = "EI SMS",
                expected = ExpectedTransaction(
                    amount = BigDecimal("1123.12"),
                    currency = "AED",
                    type = TransactionType.EXPENSE,
                    accountLast4 = "5123",
                    balance = BigDecimal("12123.12")
                )
            ),
            // Sample 4: Credit Card Purchase -> EXPENSE (uses "Available Limit")
            ParserTestCase(
                name = "Credit Card Purchase",
                message = """
                    Credit Card Purchase
                    Card Ending: 1234
                    At: ROXY CINEMA - Dubai Hi, Dubai
                    Amount: AED 123.00
                    Date: 21/12/2024, 20:12
                    Available Limit: AED 123,123.12
                """.trimIndent(),
                sender = "EI SMS",
                expected = ExpectedTransaction(
                    amount = BigDecimal("123.00"),
                    currency = "AED",
                    type = TransactionType.EXPENSE,
                    merchant = "ROXY CINEMA - Dubai Hi, Dubai",
                    accountLast4 = "1234",
                    reportedAvailableCredit = ParsedAvailableCredit(BigDecimal("123123.12"), "AED"),
                    expectNullBalance = true
                )
            ),
            // Sample 5: Credit Card payment receipt -> NON-transaction (return null)
            ParserTestCase(
                name = "Credit Card payment receipt (confirmation, not a transaction)",
                message = "This is to confirm receipt of your payment of AED 123.00 towards your Credit Card starting with 123456  on 21/12/2024. Available limit is   AED 123,123.12.",
                sender = "EI SMS",
                shouldParse = false
            ),
            // Sample 6: ATM Withdrawal -> EXPENSE
            ParserTestCase(
                name = "ATM Withdrawal",
                message = """
                    ATM Withdrawal
                    Debit Card Ending: 1234
                    From: ABU DHABI UAEAE, ABU DHABI
                    Amount: AED 123.00
                    Date: 21/12/2024, 20:12
                    Available Balance: AED 123.12
                """.trimIndent(),
                sender = "EI SMS",
                expected = ExpectedTransaction(
                    amount = BigDecimal("123.00"),
                    currency = "AED",
                    type = TransactionType.EXPENSE,
                    merchant = "ATM Withdrawal: ABU DHABI UAEAE, ABU DHABI",
                    accountLast4 = "1234",
                    balance = BigDecimal("123.12")
                )
            ),
            // Sample 7: Online Banking Transfer -> EXPENSE
            ParserTestCase(
                name = "Online Banking Transfer",
                message = "Online Banking Transfer From Account: 123XXX12XXX12 Amount: AED 12,123.00 Date: 21/12/2024 20:12 Available Balance: AED 123,123.12",
                sender = "EI SMS",
                expected = ExpectedTransaction(
                    amount = BigDecimal("12123.00"),
                    currency = "AED",
                    type = TransactionType.EXPENSE,
                    accountLast4 = "1212",
                    balance = BigDecimal("123123.12")
                )
            ),
            // Sample 8: Telegraphic Transfer Received -> INCOME
            ParserTestCase(
                name = "Telegraphic Transfer Received",
                message = "Telegraphic Transfer Received To Account: 123XXX12XXX12 Amount: AED 12.00 Date: 21/12/2024 00:12 Available Balance: AED 123,123.12",
                sender = "EI SMS",
                expected = ExpectedTransaction(
                    amount = BigDecimal("12.00"),
                    currency = "AED",
                    type = TransactionType.INCOME,
                    accountLast4 = "1212",
                    balance = BigDecimal("123123.12")
                )
            ),
            // Sample 9: Salary Deposited -> INCOME
            ParserTestCase(
                name = "Salary Deposited",
                message = "Salary Deposited Account: 123XXX12XXX12 Amount: AED 123,123.12 Date: 21/12/2024 22:44 Available Balance: AED 123,123.12",
                sender = "EI SMS",
                expected = ExpectedTransaction(
                    amount = BigDecimal("123123.12"),
                    currency = "AED",
                    type = TransactionType.INCOME,
                    accountLast4 = "1212",
                    balance = BigDecimal("123123.12")
                )
            ),
            // Non-transaction: OTP -> return null
            ParserTestCase(
                name = "OTP message is not a transaction",
                message = "Your OTP for Emirates Islamic online banking is 123456. Do not share it with anyone.",
                sender = "EI SMS",
                shouldParse = false
            )
        )

        val handleChecks = listOf(
            "EI SMS" to true,
            "EISMS" to true,
            "OTHER" to false,
            "EMIRATESNBD" to false,
            "ENBD" to false,
            "ADCB" to false,
            "EI" to false
        )

        return ParserTestUtils.runTestSuite(parser, cases, handleChecks, "Emirates Islamic Bank Parser")
    }

    /**
     * International / foreign-currency transactions. UAE banks report the
     * transaction in the spend currency (e.g. USD/EUR) while the account's
     * Available Balance stays in AED. The parser should surface the spend
     * currency + amount, and read the AED balance unchanged.
     */
    @TestFactory
    fun `emirates islamic parser handles foreign currency`(): List<DynamicTest> {
        val cases = listOf(
            // International debit card purchase billed in USD.
            ParserTestCase(
                name = "Debit Card Purchase in USD",
                message = """
                    Debit Card Purchase
                    Card Ending: 1111
                    At: AMAZON.COM, USA
                    Amount: USD 50.00
                    Date: 21/12/2024 20:18
                    Available Balance: AED 12,123.12
                """.trimIndent(),
                sender = "EI SMS",
                expected = ExpectedTransaction(
                    amount = BigDecimal("50.00"),
                    currency = "USD",
                    type = TransactionType.EXPENSE,
                    merchant = "AMAZON.COM, USA",
                    accountLast4 = "1111",
                    balance = BigDecimal("12123.12")
                )
            ),
            // International credit card purchase billed in EUR (uses "Available Limit").
            ParserTestCase(
                name = "Credit Card Purchase in EUR",
                message = """
                    Credit Card Purchase
                    Card Ending: 1234
                    At: ZARA, MADRID
                    Amount: EUR 20.00
                    Date: 21/12/2024, 20:12
                    Available Limit: AED 5,000.00
                """.trimIndent(),
                sender = "EI SMS",
                expected = ExpectedTransaction(
                    amount = BigDecimal("20.00"),
                    currency = "EUR",
                    type = TransactionType.EXPENSE,
                    merchant = "ZARA, MADRID",
                    accountLast4 = "1234",
                    reportedAvailableCredit = ParsedAvailableCredit(BigDecimal("5000.00"), "AED"),
                    expectNullBalance = true
                )
            ),
            // Inbound telegraphic transfer received in GBP.
            ParserTestCase(
                name = "Telegraphic Transfer Received in GBP",
                message = "Telegraphic Transfer Received To Account: 123XXX12XXX12 Amount: GBP 100.00 Date: 21/12/2024 00:12 Available Balance: AED 123,123.12",
                sender = "EI SMS",
                expected = ExpectedTransaction(
                    amount = BigDecimal("100.00"),
                    currency = "GBP",
                    type = TransactionType.INCOME,
                    accountLast4 = "1212",
                    balance = BigDecimal("123123.12")
                )
            )
        )

        return ParserTestUtils.runTestSuite(parser, cases, emptyList(), "Emirates Islamic foreign-currency")
    }

    @TestFactory
    fun `factory resolves emirates islamic`(): List<DynamicTest> {
        val cases = listOf(
            SimpleTestCase(
                bankName = "Emirates Islamic",
                sender = "EI SMS",
                currency = "AED",
                message = """
                    Debit Card Purchase
                    Card Ending: 1111
                    At: talabat.com, DUBAI
                    Amount: AED 12.34
                    Date: 21/12/2024 20:18
                    Available Balance: AED 12,123.12
                """.trimIndent(),
                expected = ExpectedTransaction(
                    amount = BigDecimal("12.34"),
                    currency = "AED",
                    type = TransactionType.EXPENSE
                ),
                shouldHandle = true
            )
        )

        return ParserTestUtils.runFactoryTestSuite(cases, "Factory smoke tests")
    }
}
