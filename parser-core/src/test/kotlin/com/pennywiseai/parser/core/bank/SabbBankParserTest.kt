package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.test.ExpectedTransaction
import com.pennywiseai.parser.core.test.ParserTestCase
import com.pennywiseai.parser.core.test.ParserTestUtils
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.math.BigDecimal

class SabbBankParserTest {

    @TestFactory
    fun `sabb parser handles representative messages`(): List<DynamicTest> {
        val parser = SabbBankParser()

        val testCases = listOf(
            ParserTestCase(
                name = "POS purchase via Samsung Pay",
                message = """
                    شراء عبر نقاط البيع
                    بطاقة: ***1111;mada(Samsung Pay);
                    مبلغ: SAR 56.00
                    لدى: TANOOR ALTAHI REST×
                    في: 2026-05-06 20:02:46
                """.trimIndent(),
                sender = "SAB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("56.00"),
                    currency = "SAR",
                    type = TransactionType.EXPENSE,
                    merchant = "TANOOR ALTAHI REST",
                    accountLast4 = "1111",
                    isFromCard = true
                )
            ),
            ParserTestCase(
                name = "Online / internet purchase via Mada",
                message = """
                    شراء إنترنت
                    بطاقة: ***1111;مدى
                    من: ***999
                    مبلغ: 126.28 SAR
                    لدى: AMAZON SA××AL Madin
                    في: 2026-04-28 09:35:17
                """.trimIndent(),
                sender = "SAB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("126.28"),
                    currency = "SAR",
                    type = TransactionType.EXPENSE,
                    merchant = "AMAZON SA××AL Madin",
                    accountLast4 = "1111",
                    isFromCard = true
                )
            ),
            ParserTestCase(
                name = "Outgoing local transfer with fees",
                message = """
                    حوالة صادرة مقبولة
                    من: **9999
                    إلى: KHALID Ahmed
                    آيبان: **8888
                    بنك إس تي سي
                    مبلغ: SAR 200.00
                    رسوم: SAR 0.57
                    في: 2026-04-30 11:04:57
                """.trimIndent(),
                sender = "SAB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("200.00"),
                    currency = "SAR",
                    type = TransactionType.EXPENSE,
                    merchant = "KHALID Ahmed",
                    accountLast4 = "9999"
                )
            ),
            ParserTestCase(
                name = "Incoming transfer / deposit",
                message = """
                    إيداع حوالة واردة
                    من: FAHAD Ahmed
                    إلى: **9999
                    آيبان: **7777
                    البنك العربي الوطني
                    مبلغ: SAR 75.00
                    في: 2026-05-05 00:59:09
                """.trimIndent(),
                sender = "SAB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("75.00"),
                    currency = "SAR",
                    type = TransactionType.INCOME,
                    merchant = "FAHAD Ahmed",
                    accountLast4 = "9999"
                )
            ),
            ParserTestCase(
                name = "English PoS purchase",
                message = """
                    PoS Purchase
                    SAB mada(Google Pay) Card (1111) from (***999) was used at HOTPOT CAESAR 21 for SAR 47.00 on 2026-12-20 10:15:22.
                """.trimIndent(),
                sender = "SAB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("47.00"),
                    currency = "SAR",
                    type = TransactionType.EXPENSE,
                    merchant = "HOTPOT CAESAR 21",
                    accountLast4 = "1111",
                    isFromCard = true
                )
            ),
            ParserTestCase(
                name = "English online purchase",
                message = """
                    Online Purchase
                    By: ***1111;mada
                    From: ***999
                    Amount: SAR 75.00
                    At: ONE TIME CAFE
                    Date: 2026-12-22 19:05:00
                """.trimIndent(),
                sender = "SAB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("75.00"),
                    currency = "SAR",
                    type = TransactionType.EXPENSE,
                    merchant = "ONE TIME CAFE",
                    accountLast4 = "1111",
                    isFromCard = true
                )
            ),
            ParserTestCase(
                name = "English international purchase",
                message = """
                    PoS International Purchase
                    By: ***1111;mada
                    At: Google Play
                    Country: UNITED STATES
                    From: ***999
                    Amount: SAR 480.00
                    Date: 2026-12-05 11:10:15
                """.trimIndent(),
                sender = "SAB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("480.00"),
                    currency = "SAR",
                    type = TransactionType.EXPENSE,
                    merchant = "Google Play",
                    accountLast4 = "1111",
                    isFromCard = true
                )
            ),
            ParserTestCase(
                name = "English outgoing transfer",
                message = """
                    Funds Transfer Accepted (sarie)
                    From: **9999
                    To: SAMPLE PERSON ONE
                    IBAN: **8888
                    The Saudi Investment Bank
                    Amount: SAR 150.00
                    Fees: SAR 0.57
                    On: 2026-12-20 12:05:41
                """.trimIndent(),
                sender = "SAB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("150.00"),
                    currency = "SAR",
                    type = TransactionType.EXPENSE,
                    merchant = "SAMPLE PERSON ONE",
                    accountLast4 = "9999",
                    isFromCard = false
                )
            ),
            ParserTestCase(
                name = "English ATM withdrawal",
                message = """
                    ATM Withdrawal
                    Account (***999) was debited with SAR 80.00 by (1111) on 2026-12-20 12:14:09 at JIDDAH
                """.trimIndent(),
                sender = "SAB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("80.00"),
                    currency = "SAR",
                    type = TransactionType.EXPENSE,
                    merchant = "ATM Withdrawal",
                    accountLast4 = "999",
                    isFromCard = false
                )
            ),
            ParserTestCase(
                name = "English incoming transfer",
                message = """
                    Fund Transfer Credited (sarie)
                    From: SAMPLE PERSON TWO
                    The Saudi Investment Bank
                    To: **9999
                    IBAN: **7777
                    The Saudi Investment Bank
                    Amount: SAR 25.00
                    On: 2026-12-20 12:20:30
                """.trimIndent(),
                sender = "SAB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("25.00"),
                    currency = "SAR",
                    type = TransactionType.INCOME,
                    merchant = "SAMPLE PERSON TWO",
                    accountLast4 = "9999",
                    isFromCard = false
                )
            ),
            ParserTestCase(
                name = "English incoming transfer from a name with an Arabic keyword",
                message = "Fund Transfer Credited (sarie)\nFrom: شركة سداد\nTo: **9999\nAmount: SAR 25.00",
                sender = "SAB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("25.00"),
                    currency = "SAR",
                    type = TransactionType.INCOME,
                    merchant = "شركة سداد",
                    accountLast4 = "9999",
                    isFromCard = false
                )
            ),
            ParserTestCase(
                name = "A rejected transfer is not recorded",
                message = "Funds Transfer Rejected (sarie)\nFrom: **9999\nTo: SAMPLE PERSON ONE\nAmount: SAR 150.00",
                sender = "SAB",
                shouldParse = false
            ),
            ParserTestCase(
                name = "A refund title is not recorded as spending",
                message = "Online Purchase Refund\nBy: ***1111;mada\nAmount: SAR 75.00\nAt: Hungerstation",
                sender = "SAB",
                shouldParse = false
            ),
            ParserTestCase(
                name = "One-time code is not a transaction",
                message = "Online Purchase\nOTP: 123456\nAmount: SAR 75.00\nAt: Hungerstation",
                sender = "SAB",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Verification code is not a transaction",
                message = "Online Purchase\nVerification code: 123456\nAmount: SAR 75.00\nAt: Hungerstation",
                sender = "SAB",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Salary credit (حوالة راتب) as income",
                message = """
                    حوالة راتب
                    إلى: **001
                    مبلغ: 12,345.67 SAR
                    في: 2026-05 21 10:00:00
                """.trimIndent(),
                sender = "SAB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("12345.67"),
                    currency = "SAR",
                    type = TransactionType.INCOME,
                    merchant = "Salary",
                    accountLast4 = "001"
                )
            )
        )

        val handleCases = listOf(
            "SAB" to true,
            "JD-SAB-S" to true,
            "SABB" to true,
            "JD-HDFCBK-S" to false,
            "UNKNOWN" to false
        )

        return ParserTestUtils.runTestSuite(
            parser = parser,
            testCases = testCases,
            handleCases = handleCases,
            suiteName = "SABB Parser Suite"
        )
    }
}
