package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.test.ExpectedTransaction
import com.pennywiseai.parser.core.test.ParserTestCase
import com.pennywiseai.parser.core.test.ParserTestUtils
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.math.BigDecimal

class WBSCBLBankParserTest {

    private val parser = WBSCBLBankParser()

    @TestFactory
    fun `wbscbl parser handles common cases`(): List<DynamicTest> {
        val cases = listOf(
            ParserTestCase(
                name = "UPI debit to masked account",
                message = "Your a/c no. XXXXXXXXXXXX is debited for Rs.96.00 on 09-12-26 and credited to a/c no. XXXXXXXXXXXX (UPI Ref no 634312247893743).WBSCBL",
                sender = "JX-WBSCBL-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("96.00"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    merchant = "UPI Payment",
                    reference = "634312247893743",
                    expectNullAccountLast4 = true,
                    expectNullBalance = true
                )
            ),
            ParserTestCase(
                name = "UPI debit with double space before 'is'",
                message = "Your a/c no. XXXXXXXXXXX  is debited for Rs.19.00 on 18-11-26 and credited to a/c no. XXXXXXXXXXXX (UPI Ref no 3194317905336963).WBSCBL",
                sender = "JK-WBCBL-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("19.00"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    merchant = "UPI Payment",
                    reference = "3194317905336963",
                    expectNullAccountLast4 = true,
                    expectNullBalance = true
                )
            )
        )

        val handleChecks = listOf(
            "JX-WBSCBL-S" to true,
            "JD-WBSCBL-S" to true,
            "VM-WBSCBL-S" to true,
            "JK-WBCBL-S" to true,
            "VM-KELBNK-S" to false,
            "HDFCBK" to false,
            "" to false
        )

        return ParserTestUtils.runTestSuite(parser, cases, handleChecks, "WBSCBL Bank Parser")
    }
}
