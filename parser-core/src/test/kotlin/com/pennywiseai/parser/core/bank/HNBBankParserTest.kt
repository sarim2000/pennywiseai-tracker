package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.test.ExpectedTransaction
import com.pennywiseai.parser.core.test.ParserTestCase
import com.pennywiseai.parser.core.test.ParserTestUtils
import com.pennywiseai.parser.core.test.SimpleTestCase
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.math.BigDecimal

class HNBBankParserTest {

    @TestFactory
    fun `hnb parser handles common cases`(): List<DynamicTest> {
        val parser = HNBBankParser()

        val cases = listOf(
            ParserTestCase(
                name = "Card purchase (POS)",
                message = "HNB SMS ALERT: PURCHASE, Debit account:0123***4567,Location:DEMO JEWELLERS - CCC, LK,Amount(Approx.):3000.00 LKR,Av.Bal:85472.75 LKR,Date:15.11.26,Time:15:43, Hot Line:0112462462",
                sender = "HNB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("3000.00"),
                    currency = "LKR",
                    type = TransactionType.EXPENSE,
                    merchant = "DEMO JEWELLERS - CCC",
                    accountLast4 = "4567",
                    balance = BigDecimal("85472.75"),
                    isFromCard = false,
                    expectNullReference = true
                )
            ),
            ParserTestCase(
                name = "Card purchase, dash without a leading space",
                message = "HNB SMS ALERT: PURCHASE, Debit account:0123***4567,Location:DEMO SUPERMARKET- MC, LK,Amount(Approx.):350.00 LKR,Av.Bal:88472.75 LKR,Date:15.11.26,Time:13:39, Hot Line:0112462462",
                sender = "HNB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("350.00"),
                    currency = "LKR",
                    type = TransactionType.EXPENSE,
                    merchant = "DEMO SUPERMARKET- MC",
                    accountLast4 = "4567",
                    balance = BigDecimal("88472.75")
                )
            ),
            ParserTestCase(
                name = "Card purchase, location padded with trailing spaces",
                message = "HNB SMS ALERT: PURCHASE, Debit account:0123***4567,Location:J DOE                    , LK,Amount(Approx.):1190.00 LKR,Av.Bal:92523.75 LKR,Date:14.11.26,Time:14:06, Hot Line:0112462462",
                sender = "HNB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("1190.00"),
                    currency = "LKR",
                    type = TransactionType.EXPENSE,
                    merchant = "J DOE",
                    accountLast4 = "4567",
                    balance = BigDecimal("92523.75")
                )
            ),
            ParserTestCase(
                name = "Online (card not present)",
                message = "HNB SMS ALERT:INTERNET, Account:0123***4567,Location:DEMO PAYLATER, LK,Amount(Approx.):4863.33 LKR,Av.Bal:80609.42 LKR,Date:15.11.26,Time:19:14, Hot Line:0112462462",
                sender = "HNB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("4863.33"),
                    currency = "LKR",
                    type = TransactionType.EXPENSE,
                    merchant = "DEMO PAYLATER",
                    accountLast4 = "4567",
                    balance = BigDecimal("80609.42")
                )
            ),
            ParserTestCase(
                name = "Online, foreign merchant still charged in LKR",
                message = "HNB SMS ALERT:INTERNET, Account:0123***4567,Location:Demo Online Store, US,Amount(Approx.):550.00 LKR,Av.Bal:79394.43 LKR,Date:16.11.26,Time:17:39, Hot Line:0112462462",
                sender = "HNB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("550.00"),
                    currency = "LKR",
                    type = TransactionType.EXPENSE,
                    merchant = "Demo Online Store",
                    accountLast4 = "4567",
                    balance = BigDecimal("79394.43")
                )
            ),
            ParserTestCase(
                name = "Online, hypothetical foreign-currency amount keeps its code (not seen yet)",
                message = "HNB SMS ALERT:INTERNET, Account:0123***4567,Location:Demo Online Store, US,Amount(Approx.):12.50 USD,Av.Bal:79394.43 LKR,Date:16.11.26,Time:17:39, Hot Line:0112462462",
                sender = "HNB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("12.50"),
                    currency = "USD",
                    type = TransactionType.EXPENSE,
                    merchant = "Demo Online Store",
                    accountLast4 = "4567",
                    balance = BigDecimal("79394.43"),
                    accountCurrency = "LKR"
                )
            ),
            ParserTestCase(
                name = "Balance without decimals or currency stops at the delimiter",
                message = "HNB SMS ALERT:INTERNET, Account:0123***4567,Location:Demo Online Store, US,Amount(Approx.):12.50 USD,Av.Bal:79394,Date:16.11.26,Time:17:39, Hot Line:0112462462",
                sender = "HNB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("12.50"),
                    currency = "USD",
                    type = TransactionType.EXPENSE,
                    merchant = "Demo Online Store",
                    accountLast4 = "4567",
                    balance = BigDecimal("79394"),
                    accountCurrency = "LKR"
                )
            ),
            ParserTestCase(
                name = "ATM withdrawal e-receipt: stated amount only, fee not added",
                message = "HNB ATM Withdrawal e-Receipt\nAmt(Approx.):  1000.00 LKR\nA/C: 0123***4567\nTxn Fee: 5.00LKR\nLocation: HNB DEMO BRANCH 01, LKA\nTerm ID: 001234\nDate: 15.11.26 Time:14:29\nTxn No: 1234567890\nAvl Bal: 91518.75 LKR\nHotline:94112462462",
                sender = "HNB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("1000.00"),
                    currency = "LKR",
                    type = TransactionType.EXPENSE,
                    merchant = "ATM Withdrawal",
                    reference = "1234567890",
                    accountLast4 = "4567",
                    balance = BigDecimal("91518.75"),
                    isFromCard = false
                )
            ),
            ParserTestCase(
                name = "OTP is not a transaction",
                message = "123456 is your HNB OTP for online transaction. Do not share it with anyone.",
                sender = "HNB",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Promotional message is not a transaction",
                message = "HNB special offer: get 10% off at Demo Store this weekend. Visit our branch for details.",
                sender = "HNB",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Unrecognised alert type returns null",
                message = "HNB SMS ALERT: DEPOSIT, Credit account:0123***4567,Amount(Approx.):2000.00 LKR,Av.Bal:85472.75 LKR,Date:15.11.26,Time:15:43, Hot Line:0112462462",
                sender = "HNB",
                shouldParse = false
            )
        )

        val handleCases = listOf(
            "HNB" to true,
            "hnb" to true,
            " HNB " to true,
            "H N B" to true,
            "HNB-" to true,
            "HNBX" to false,
            "XHNB" to false,
            "NDB" to false,
            "HNBLK" to false,
            "ComBank" to false,
            "" to false
        )

        return ParserTestUtils.runTestSuite(parser, cases, handleCases, "HNB Parser Tests")
    }

    @TestFactory
    fun `factory resolves HNB sender`(): List<DynamicTest> {
        val cases = listOf(
            SimpleTestCase(
                bankName = "Hatton National Bank",
                sender = "HNB",
                currency = "LKR",
                message = "HNB SMS ALERT: PURCHASE, Debit account:0123***4567,Location:DEMO JEWELLERS - CCC, LK,Amount(Approx.):3000.00 LKR,Av.Bal:85472.75 LKR,Date:15.11.26,Time:15:43, Hot Line:0112462462",
                expected = ExpectedTransaction(
                    amount = BigDecimal("3000.00"),
                    currency = "LKR",
                    type = TransactionType.EXPENSE,
                    merchant = "DEMO JEWELLERS - CCC",
                    accountLast4 = "4567",
                    balance = BigDecimal("85472.75")
                ),
                shouldHandle = true
            ),
            SimpleTestCase(
                description = "Lower-case sender with an ATM e-receipt",
                bankName = "Hatton National Bank",
                sender = "hnb",
                currency = "LKR",
                message = "HNB ATM Withdrawal e-Receipt\nAmt(Approx.):  1000.00 LKR\nA/C: 0123***4567\nTxn Fee: 5.00LKR\nLocation: HNB DEMO BRANCH 01, LKA\nTerm ID: 001234\nDate: 15.11.26 Time:14:29\nTxn No: 1234567890\nAvl Bal: 91518.75 LKR\nHotline:94112462462",
                expected = ExpectedTransaction(
                    amount = BigDecimal("1000.00"),
                    currency = "LKR",
                    type = TransactionType.EXPENSE,
                    merchant = "ATM Withdrawal",
                    accountLast4 = "4567",
                    balance = BigDecimal("91518.75")
                ),
                shouldHandle = true
            ),
            SimpleTestCase(
                description = "HNB OTP is not parsed",
                bankName = "Hatton National Bank",
                sender = "HNB",
                currency = "LKR",
                message = "123456 is your HNB OTP for online transaction. Do not share it with anyone.",
                shouldParse = false,
                shouldHandle = true
            )
        )

        return ParserTestUtils.runFactoryTestSuite(cases, "HNB factory tests")
    }
}
