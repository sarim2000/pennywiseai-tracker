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

/** Every shop, amount, date, card number and phone number here is made up. */
class EgyptPostParserTest {

    private val bankName = "Egypt Post"

    private val senders = listOf("EGYPT POST", "Egypt Post", "egypt post", "EGYPT-POST", "EGYPT_POST", "EgyptPost")

    private val purchase =
        "تم خصم 79EGP من البطاقة رقم 4321 عند TEST Prime EG يوم 15-03 الساعة 11:45 المتاح 20.50 جم للمزيد اتصل ب 00000"

    private val transactions = listOf(
        ParserTestCase(
            name = "Card purchase with the balance left",
            message = "تم خصم 79EGP من البطاقة رقم 4321 عند TEST Prime EG يوم 15-03 الساعة 11:45 المتاح 20.50 جم للمزيد اتصل ب 00000",
            sender = "EGYPT POST",
            expected = ExpectedTransaction(
                amount = BigDecimal("79"),
                currency = "EGP",
                type = TransactionType.EXPENSE,
                merchant = "TEST Prime EG",
                accountLast4 = "4321",
                balance = BigDecimal("20.50"),
                isFromCard = true,
                expectNullAccountCurrency = true,
                expectNullReference = true
            )
        ),
        ParserTestCase(
            name = "Debit card purchase in dollars, no balance, leaves the account currency open",
            message = "تم خصم 12.5USD من بطاقة الخصم المباشر رقم 4321 عند TEST *SHOP يوم 15-03 الساعة 11:45 للمزيد اتصل ب 00000",
            sender = "EGYPT POST",
            expected = ExpectedTransaction(
                amount = BigDecimal("12.5"),
                currency = "USD",
                type = TransactionType.EXPENSE,
                merchant = "TEST *SHOP",
                accountLast4 = "4321",
                isFromCard = true,
                expectNullBalance = true,
                expectNullAccountCurrency = true
            )
        ),
        ParserTestCase(
            name = "Card purchase in dollars, balance quoted in EGP",
            // Not seen as such: the known message with another currency, so it isn't a literal
            // that BankSamplesDocTest could publish.
            message = purchase.replace("79EGP", "12.5USD"),
            sender = "EGYPT POST",
            expected = ExpectedTransaction(
                amount = BigDecimal("12.5"),
                currency = "USD",
                type = TransactionType.EXPENSE,
                merchant = "TEST Prime EG",
                accountLast4 = "4321",
                balance = BigDecimal("20.50"),
                isFromCard = true,
                accountCurrency = "EGP"
            )
        ),
        ParserTestCase(
            name = "Invisible marks around and inside the numbers",
            message = "\u200Fتم خصم \u202A7\u200B9EGP\u202C من البطاقة رقم \u200E43\u200B21\u200F عند TEST Prime EG يوم \u206615-03\u2069 الساعة 11:45 المتاح \u061C20.50 جم للمزيد اتصل ب 00000",
            sender = "EGYPT POST",
            expected = ExpectedTransaction(
                amount = BigDecimal("79"),
                currency = "EGP",
                type = TransactionType.EXPENSE,
                merchant = "TEST Prime EG",
                accountLast4 = "4321",
                balance = BigDecimal("20.50"),
                isFromCard = true
            )
        )
    )

    // Only the promotion is Egypt Post's own wording; the rest are ones other Egyptian banks use.
    private val ignored = listOf(
        "WIN rewards promotion" to
            "برنامج WIN من البريد المصري - لقد تم إضافة 10 وين في محفظتك بنجاح.",
        "Declined payment" to
            "لم يتم خصم 300.00 جم من  بطاقه  ***4321 -15/03 - TEST SHOP عطل فنى-يرجى المحاوله لاحقا",
        "Card payment reminder" to
            "يرجى سداد 500.00 جم كحد ادنى من9000.00جم مديونية الشهر لبطاقة4321 قبل25-03للمزيد ادخل على بنكي موبايل تجاهل الرسالة فى حالة السداد",
        "Payment code with an amount" to
            "Please use the below code 000000 to confirm a payment of EGP 300.00"
    )

    @TestFactory
    fun `egypt post parser handles card purchases`(): List<DynamicTest> =
        ParserTestUtils.runTestSuite(
            parser = EgyptPostParser(),
            testCases = transactions,
            handleCases = senders.map { it to true } +
                listOf("POST", "EGYPT", "CA-Egypt", "HDB t 19995", "Banque Misr").map { it to false },
            suiteName = "Egypt Post"
        )

    @TestFactory
    fun `egypt post parser ignores non-transactions`(): List<DynamicTest> =
        ParserTestUtils.runTestSuite(
            EgyptPostParser(),
            ignored.map { (name, message) ->
                ParserTestCase(name = name, message = message, sender = "EGYPT POST", shouldParse = false)
            }
        )

    @TestFactory
    fun `factory routes EGYPT POST to egypt post`(): List<DynamicTest> {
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
                sender = "EGYPT POST",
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
