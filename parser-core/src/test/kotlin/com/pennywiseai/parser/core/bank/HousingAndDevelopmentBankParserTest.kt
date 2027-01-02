package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.test.ExpectedTransaction
import com.pennywiseai.parser.core.test.ParserTestCase
import com.pennywiseai.parser.core.test.ParserTestUtils
import com.pennywiseai.parser.core.test.SimpleTestCase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import java.math.BigDecimal

/** Every name, amount, date, phone number and reference here is made up. */
class HousingAndDevelopmentBankParserTest {

    private val bankName = "Housing & Development Bank"

    private val senders = listOf("HDB t 19995", "HDB T 19995", "hdb t 19995", "HDB-T-19995", "HDBt19995")

    private val transactions = listOf(
        ParserTestCase(
            name = "InstaPay transfer received",
            message = "Dear Valued Customer, you have received an IPN Transfer of EGP 750.50 from TEST PERSON with transaction no. FT00000ABCDE on 2026-03-15. Should you require further information, please call 00000.",
            sender = "HDB t 19995",
            expected = ExpectedTransaction(
                amount = BigDecimal("750.50"),
                currency = "EGP",
                type = TransactionType.INCOME,
                merchant = "TEST PERSON",
                reference = "FT00000ABCDE",
                isFromCard = false,
                expectNullAccountLast4 = true,
                expectNullBalance = true,
                expectNullAccountCurrency = true
            )
        ),
        ParserTestCase(
            name = "InstaPay transfer sent names no recipient",
            message = "Dear Valued Customer, your IPN Transfer of EGP 2,000.00 with transaction no. FT00000FGHIJ on 2026-03-15 is done successfully, For any assistance, please call 00000. T and C’s applied.",
            sender = "HDB t 19995",
            expected = ExpectedTransaction(
                amount = BigDecimal("2000.00"),
                currency = "EGP",
                type = TransactionType.EXPENSE,
                merchant = "InstaPay Transfer",
                reference = "FT00000FGHIJ",
                isFromCard = false,
                expectNullAccountLast4 = true,
                expectNullBalance = true,
                expectNullAccountCurrency = true
            )
        ),
        ParserTestCase(
            name = "Invisible marks around and inside the values",
            message = "\u200EDear Valued Customer, you have received an IPN Transfer of EGP \u202A750\u200B.50\u202C from \u200FTEST PERSON\u200E with transaction no. \u2066FT00000ABCDE\u2069 on 2026-03-15. Should you require further information, please call 00000.",
            sender = "HDB t 19995",
            expected = ExpectedTransaction(
                amount = BigDecimal("750.50"),
                currency = "EGP",
                type = TransactionType.INCOME,
                merchant = "TEST PERSON",
                reference = "FT00000ABCDE",
                expectNullAccountLast4 = true
            )
        )
    )

    // No other HDB wording is known, so these are a transfer notice cut short and wordings
    // that other Egyptian banks use.
    private val ignored = listOf(
        "Transfer that doesn't say it was done" to
            "Dear Valued Customer, your IPN Transfer of EGP 2,000.00 with transaction no. FT00000FGHIJ on 2026-03-15",
        "Payment code with an amount" to
            "Please use the below code 000000 to confirm a payment of EGP 300.00",
        "Declined payment" to
            "تم رفض معاملة 300.00 من بطاقه ***4321 فى 15/03 11:00- TEST SHOP لتخطي حد الاستخدام المسموح",
        "Card payment reminder" to
            "يرجى سداد 500.00 جم كحد ادنى من9000.00جم مديونية الشهر لبطاقة4321 قبل25-03للمزيد ادخل على بنكي موبايل تجاهل الرسالة فى حالة السداد",
        "Promotion" to
            "برنامج WIN من البريد المصري - لقد تم إضافة 10 وين في محفظتك بنجاح."
    )

    @TestFactory
    fun `hdb parser handles both transfer notices`(): List<DynamicTest> =
        ParserTestUtils.runTestSuite(
            parser = HousingAndDevelopmentBankParser(),
            testCases = transactions,
            // "HDB" and the HDBFSL headers belong to HDB Financial Services in India.
            handleCases = senders.map { it to true } +
                listOf("HDB", "HDBFSL", "VM-HDBFSL-S", "HDFCBK", "CA-Egypt", "EGYPT POST").map { it to false },
            suiteName = "Housing & Development Bank"
        )

    @TestFactory
    fun `hdb parser ignores anything else`(): List<DynamicTest> =
        ParserTestUtils.runTestSuite(
            HousingAndDevelopmentBankParser(),
            ignored.map { (name, message) ->
                ParserTestCase(name = name, message = message, sender = "HDB t 19995", shouldParse = false)
            }
        )

    @TestFactory
    fun `factory routes HDB t 19995 to hdb`(): List<DynamicTest> {
        val routed = transactions.map {
            SimpleTestCase(
                bankName = bankName,
                sender = it.sender,
                currency = "EGP",
                message = it.message,
                expected = it.expected,
                shouldHandle = true,
                description = "Routed: ${it.name}"
            )
        }
        val skipped = ignored.map { (name, message) ->
            SimpleTestCase(
                bankName = bankName,
                sender = "HDB t 19995",
                currency = "EGP",
                message = message,
                shouldParse = false,
                description = "Ignored: $name"
            )
        }
        return ParserTestUtils.runFactoryTestSuite(routed + skipped)
    }

    @TestFactory
    fun `no other parser claims the sender`(): List<DynamicTest> = senders.map { sender ->
        dynamicTest(sender) {
            assertEquals(listOf(bankName), BankParserFactory.getParsers(sender).map { it.getBankName() })
        }
    }
}
