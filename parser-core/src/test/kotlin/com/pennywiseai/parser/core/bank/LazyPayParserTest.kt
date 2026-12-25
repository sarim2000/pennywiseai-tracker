package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.test.ExpectedTransaction
import com.pennywiseai.parser.core.test.ParserTestCase
import com.pennywiseai.parser.core.test.ParserTestUtils
import org.junit.jupiter.api.*
import java.math.BigDecimal

class LazyPayParserTest {

    @TestFactory
    fun `lazypay purchases are read and repayments are not`(): List<DynamicTest> = ParserTestUtils.runTestSuite(
        LazyPayParser(),
        listOf(
            ParserTestCase(
                name = "Purchase",
                message = "Dear LazyPay Customer, your payment of Rs. 235.76 for txn TXN100000001 on Zepto Marketplace Private Limited was successful. Pay by 18th January, 2030 using https://example.com/repay",
                sender = "BP-LZYPAY-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("235.76"),
                    currency = "INR",
                    type = TransactionType.CREDIT,
                    merchant = "Zepto",
                    reference = "TXN100000001"
                )
            ),
            ParserTestCase(
                name = "Repayment",
                message = "Dear Customer - Thanks for your payment of Rs. 239.59 against your LazyPay statement. Explore more offers today on https://example.com",
                sender = "JM-LZYPAY-S",
                shouldParse = false
            )
        ),
        emptyList(),
        "LazyPay Parser"
    )
}
