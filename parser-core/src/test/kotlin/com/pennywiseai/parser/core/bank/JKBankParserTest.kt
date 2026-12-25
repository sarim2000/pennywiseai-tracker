package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.test.ExpectedTransaction
import com.pennywiseai.parser.core.test.ParserTestCase
import com.pennywiseai.parser.core.test.ParserTestUtils
import org.junit.jupiter.api.*
import java.math.BigDecimal

class JKBankParserTest {

    @TestFactory
    fun `jk bank upi debit without a payee is named UPI`(): List<DynamicTest> = ParserTestUtils.runTestSuite(
        JKBankParser(),
        listOf(
            ParserTestCase(
                name = "UPI debit in Rs",
                message = "Your A/c XXXXXXXX1111 has been debited by Rs.7500.00 via UPI txn on 01-01-30. UPI Ref: 100000000001. If not done by you, report immediately to the bank on 18008902122. JK BANK",
                sender = "AD-JKBANK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("7500.00"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    merchant = "UPI",
                    reference = "100000000001",
                    accountLast4 = "1111"
                )
            ),
            ParserTestCase(
                name = "Payer whose name starts with RS",
                message = "Your A/c XXXXXXXX1111 has been credited with INR 500.00 by RS TRADERS. JK BANK",
                sender = "AD-JKBANK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("500.00"),
                    currency = "INR",
                    type = TransactionType.INCOME,
                    merchant = "RS TRADERS",
                    accountLast4 = "1111"
                )
            )
        ),
        emptyList(),
        "JK Bank Parser"
    )
}
