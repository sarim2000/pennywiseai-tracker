package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.test.ExpectedTransaction
import com.pennywiseai.parser.core.test.ParserTestCase
import com.pennywiseai.parser.core.test.ParserTestUtils
import org.junit.jupiter.api.*
import java.math.BigDecimal

class JKBankParserTest {

    @TestFactory
    fun `jk bank names payers and reads balances`(): List<DynamicTest> = ParserTestUtils.runTestSuite(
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
            ),
            ParserTestCase(
                name = "NEFT payer named, balance with one decimal",
                message = "A/C XXX1111 Credited by INR 3500 at 15:59 by NEFT-TEST SHOP ACCOUNT-PUN.A/C Bal is INR 59714.2 Cr, Available Bal is INR 59714.2 Cr JK BANK.",
                sender = "AD-JKBANK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("3500"),
                    currency = "INR",
                    type = TransactionType.INCOME,
                    merchant = "TEST SHOP ACCOUNT-PUN",
                    accountLast4 = "1111",
                    balance = BigDecimal("59714.2")
                )
            ),
            ParserTestCase(
                name = "Money from the clearing corporation is income",
                message = "A/C XXX1111 Credited by INR 212.32 at 09:21 by RTGS-INDIAN CLEARING CORPO.A/C Bal is INR 304.47 Cr, Available Bal is INR 304.47 Cr JK BANK.",
                sender = "JM-JKBANK",
                expected = ExpectedTransaction(
                    amount = BigDecimal("212.32"),
                    currency = "INR",
                    type = TransactionType.INCOME,
                    merchant = "Indian Clearing Corporation",
                    accountLast4 = "1111",
                    balance = BigDecimal("304.47")
                )
            ),
            ParserTestCase(
                name = "Money to the clearing corporation is an investment",
                message = "A/C XXX1111 Debited by INR 212.32 at 09:21 by RTGS-INDIAN CLEARING CORPO.Available Bal is INR 304.47 Cr.To dispute Call 18008902122.JK BANK.",
                sender = "JM-JKBANK",
                expected = ExpectedTransaction(
                    amount = BigDecimal("212.32"),
                    currency = "INR",
                    type = TransactionType.INVESTMENT,
                    merchant = "Indian Clearing Corporation",
                    accountLast4 = "1111",
                    balance = BigDecimal("304.47")
                )
            )
        ),
        emptyList(),
        "JK Bank Parser"
    )

    @Test
    fun `a balance with one decimal keeps the hash it was saved under`() {
        // Saved rows were hashed with the decimal cut off ("33177.3" read as 33177).
        fun hash(balance: String) = JKBankParser().parse(
            "A/C XXX1111 Credited by INR 950 at 19:42 by mTFR/900000000/TEST SENDER.A/C Bal is INR $balance Cr, Available Bal is INR $balance Cr JK BANK.",
            "AX-JKBANK-S",
            0L
        )!!.transactionHash
        Assertions.assertEquals(hash("33177"), hash("33177.3"))
        Assertions.assertNotEquals(hash("33177"), hash("33177.30"))
    }
}
