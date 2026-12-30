package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.test.ExpectedTransaction
import com.pennywiseai.parser.core.test.ParserTestCase
import com.pennywiseai.parser.core.test.ParserTestUtils
import com.pennywiseai.parser.core.test.SimpleTestCase
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.math.BigDecimal

class RefahBankParserTest {

    private val deposit = """
        بانك رفاه
        حساب 123456789
        واريز30,000,000+
        پايا1234567890123456789 1405 پرداخت روز پدر
        مانده1,401,941,159
        5/10/03-13:03
    """.trimIndent()

    private val depositExpected = ExpectedTransaction(
        amount = BigDecimal("30000000"),
        currency = "IRR",
        // "پرداخت" in the description must not turn a deposit into spending.
        type = TransactionType.INCOME,
        merchant = "1405 پرداخت روز پدر",
        reference = "1234567890123456789",
        accountLast4 = "6789",
        balance = BigDecimal("1401941159")
    )

    @TestFactory
    fun `refah bank parser handles key paths`(): List<DynamicTest> = ParserTestUtils.runTestSuite(
        parser = RefahBankParser(),
        testCases = listOf(
            ParserTestCase("Deposit", deposit, "RefahBank", depositExpected),
            ParserTestCase(
                name = "Withdrawal keeps account numbers out of the description",
                message = """
                    بانك رفاه
                    حساب 123456789
                    برداشت200,000-
                    هزينه بسته پيامکي حساب 123456789
                    مانده1,401,741,159
                    5/10/03-14:04
                """.trimIndent(),
                sender = "RefahBank",
                expected = ExpectedTransaction(
                    amount = BigDecimal("200000"),
                    currency = "IRR",
                    type = TransactionType.EXPENSE,
                    merchant = "هزينه بسته پيامکي",
                    accountLast4 = "6789",
                    balance = BigDecimal("1401741159")
                )
            ),
            ParserTestCase(
                name = "No description line",
                message = "بانك رفاه\nحساب 123456789\nبرداشت200,000-\nمانده1,401,741,159\n5/10/03-14:04",
                sender = "RefahBank",
                expected = ExpectedTransaction(
                    amount = BigDecimal("200000"),
                    currency = "IRR",
                    type = TransactionType.EXPENSE,
                    accountLast4 = "6789",
                    balance = BigDecimal("1401741159"),
                    expectNullMerchant = true
                )
            ),
            ParserTestCase(
                name = "One-time code is not a transaction",
                message = "بانك رفاه\nرمز یکبار مصرف 123456\nمبلغ 200,000 ریال",
                sender = "RefahBank",
                shouldParse = false
            )
        ),
        handleCases = listOf("RefahBank" to true, "REFAH BANK" to true, "MELLIBANK" to false),
        suiteName = "Refah Bank"
    )

    @TestFactory
    fun `factory resolves refah bank`(): List<DynamicTest> = ParserTestUtils.runFactoryTestSuite(
        listOf(SimpleTestCase("Refah Bank", "RefahBank", "IRR", deposit, depositExpected, shouldHandle = true)),
        "Refah Bank factory"
    )
}
