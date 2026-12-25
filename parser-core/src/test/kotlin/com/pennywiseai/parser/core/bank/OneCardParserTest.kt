package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.test.ExpectedTransaction
import com.pennywiseai.parser.core.test.ParserTestCase
import com.pennywiseai.parser.core.test.ParserTestUtils
import org.junit.jupiter.api.*
import java.math.BigDecimal

class OneCardParserTest {

    @TestFactory
    fun `onecard purchases are read and bill payments are not`(): List<DynamicTest> = ParserTestUtils.runTestSuite(
        OneCardParser(),
        listOf(
            ParserTestCase(
                name = "Groceries",
                message = "You've hand-picked groceries for Rs. 109.40 at Test Mart, Hyderabad on card ending XX1234 & earned some reward points: 1crd.in/OneCrd/txns -Team OneCard",
                sender = "CP-OneCrd-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("109.40"),
                    currency = "INR",
                    type = TransactionType.CREDIT,
                    merchant = "Test Mart, Hyderabad",
                    accountLast4 = "1234"
                )
            ),
            ParserTestCase(
                name = "Fuel",
                message = "You've fueled up for Rs.  200.00 at Test Fuels, Bangal on card ending XX1234. Check here: 1crd.in/OneCrd/txns\n-OneCard",
                sender = "CP-OneCrd-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("200.00"),
                    currency = "INR",
                    type = TransactionType.CREDIT,
                    merchant = "Test Fuels, Bangal",
                    accountLast4 = "1234"
                )
            ),
            ParserTestCase(
                name = "Booking",
                message = "Bon Voyage. You've made a booking of Rs. 95.00 on Test Toll, Benga on card ending XX1234 & earned some reward points: 1crd.in/OneCrd/txns -Team OneCard",
                sender = "CP-OneCrd-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("95.00"),
                    currency = "INR",
                    type = TransactionType.CREDIT,
                    merchant = "Test Toll, Benga",
                    accountLast4 = "1234"
                )
            ),
            ParserTestCase(
                name = "Merchant with at in its name",
                message = "Bon Voyage. You've made a booking of Rs. 95.00 on The Inn at Test Lake on card ending XX1234",
                sender = "CP-OneCrd-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("95.00"),
                    currency = "INR",
                    type = TransactionType.CREDIT,
                    merchant = "The Inn at Test Lake",
                    accountLast4 = "1234"
                )
            ),
            ParserTestCase(
                name = "Declined",
                message = "You've attempted a transaction of Rs. 95.00 on Test Mart on card ending XX1234. Transaction declined.",
                sender = "CP-OneCrd-S",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Bill payment received",
                message = "Hola! that was sweet. We have received payment against your OneCard for Rs. 9,596.97 on 02 Jan 2030",
                sender = "CP-OneCrd-S",
                shouldParse = false
            )
        ),
        emptyList(),
        "OneCard Parser"
    )
}
