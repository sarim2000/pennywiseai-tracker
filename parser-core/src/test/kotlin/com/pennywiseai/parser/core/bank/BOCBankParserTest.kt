package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.test.ExpectedTransaction
import com.pennywiseai.parser.core.test.ParserTestCase
import com.pennywiseai.parser.core.test.ParserTestUtils
import com.pennywiseai.parser.core.test.SimpleTestCase
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.math.BigDecimal

class BOCBankParserTest {

    @TestFactory
    fun `boc parser handles supported transaction types`(): List<DynamicTest> {
        val parser = BOCBankParser()
        val testCases = listOf(
            ParserTestCase(
                name = "Transfer credit",
                message = "Transfer Credit Rs 2,345.67 To A/C No XXXXXXXXXX731. Balance available Rs 8,765.43 - Thank you for banking with BOC",
                sender = "BOC",
                expected = ExpectedTransaction(
                    amount = BigDecimal("2345.67"),
                    currency = "LKR",
                    type = TransactionType.INCOME,
                    merchant = "Transfer",
                    accountLast4 = "731",
                    balance = BigDecimal("8765.43"),
                    isFromCard = false
                )
            ),
            ParserTestCase(
                name = "Transfer debit",
                message = "Transfer Debit Rs 640.25 From A/C No XXXXXXXXXX731. Balance available Rs 9,123.45 - Thank you for banking with BOC",
                sender = "BOC",
                expected = ExpectedTransaction(
                    amount = BigDecimal("640.25"),
                    currency = "LKR",
                    type = TransactionType.EXPENSE,
                    merchant = "Transfer",
                    accountLast4 = "731",
                    balance = BigDecimal("9123.45"),
                    isFromCard = false
                )
            ),
            ParserTestCase(
                name = "POS or ATM transaction",
                message = "POS/ATM Transaction Rs 2,780.40 From A/C No XXXXXXXXXX731. Balance available Rs 7,342.18 - Thank you for banking with BOC",
                sender = "BOC",
                expected = ExpectedTransaction(
                    amount = BigDecimal("2780.40"),
                    currency = "LKR",
                    type = TransactionType.EXPENSE,
                    merchant = "POS/ATM Transaction",
                    accountLast4 = "731",
                    balance = BigDecimal("7342.18"),
                    isFromCard = false
                )
            ),
            ParserTestCase(
                name = "ATM cash deposit",
                message = "ATM Cash Deposit Rs 12,500.00 To A/C No XXXXXXXXXX731. Balance available Rs 21,543.21 - Thank you for banking with BOC",
                sender = "BOC",
                expected = ExpectedTransaction(
                    amount = BigDecimal("12500.00"),
                    currency = "LKR",
                    type = TransactionType.INCOME,
                    merchant = "ATM Cash Deposit",
                    accountLast4 = "731",
                    balance = BigDecimal("21543.21"),
                    isFromCard = false
                )
            ),
            ParserTestCase(
                name = "Leading whitespace",
                message = "  Transfer Debit Rs 640.25 From A/C No XXXXXXXXXX731. Balance available Rs 9,123.45 - Thank you for banking with BOC",
                sender = "BOC",
                expected = ExpectedTransaction(
                    amount = BigDecimal("640.25"),
                    currency = "LKR",
                    type = TransactionType.EXPENSE,
                    merchant = "Transfer",
                    accountLast4 = "731",
                    balance = BigDecimal("9123.45"),
                    isFromCard = false
                )
            ),
            ParserTestCase(
                name = "OTP is not a transaction",
                message = "Your BOC verification OTP is 654321. Do not share it with anyone.",
                sender = "BOC",
                shouldParse = false
            )
        )

        return ParserTestUtils.runTestSuite(
            parser = parser,
            testCases = testCases,
            handleCases = listOf(
                "BOC" to true,
                "boc" to true,
                "BOC ALERT" to false,
                "BOB" to false,
                "UNKNOWN" to false
            ),
            suiteName = "Bank of Ceylon Parser"
        )
    }

    @TestFactory
    fun `factory resolves boc`(): List<DynamicTest> {
        val cases = listOf(
            SimpleTestCase(
                bankName = "Bank of Ceylon",
                sender = "BOC",
                currency = "LKR",
                message = "Transfer Credit Rs 1,250.00 To A/C No XXXXXXXXXX731. Balance available Rs 6,400.00 - Thank you for banking with BOC",
                expected = ExpectedTransaction(
                    amount = BigDecimal("1250.00"),
                    currency = "LKR",
                    type = TransactionType.INCOME,
                    merchant = "Transfer",
                    accountLast4 = "731",
                    balance = BigDecimal("6400.00"),
                    isFromCard = false
                ),
                shouldHandle = true
            )
        )

        return ParserTestUtils.runFactoryTestSuite(cases, "Bank of Ceylon factory tests")
    }
}
