package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.ParsedAvailableCredit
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

/** Every name, shop, amount, date, card or account number and reference here is made up. */
class CreditAgricoleEgyptParserTest {

    private val bankName = "Credit Agricole Egypt"

    private val senders = listOf("CA-Egypt", "CA-EGYPT", "ca-egypt", "CA Egypt", "CA_Egypt", "CAEgypt")

    private val transactions = listOf(
        ParserTestCase(
            name = "Credit card purchase reports the limit left, not a balance",
            message = "خصم 245.50 جم  من بطاقة ***4321 في 15/03 TEST MARKET  - CAIRO  الرصيد المتاح جم 9,754.50 يمكنك متابعة معاملات بطاقتك من خلال banki Mobile",
            sender = "CA-Egypt",
            expected = ExpectedTransaction(
                amount = BigDecimal("245.50"),
                currency = "EGP",
                type = TransactionType.CREDIT,
                merchant = "TEST MARKET - CAIRO",
                accountLast4 = "4321",
                creditLimit = BigDecimal("9754.50"),
                isFromCard = true,
                reportedAvailableCredit = ParsedAvailableCredit(BigDecimal("9754.50"), "EGP"),
                expectNullBalance = true,
                expectNullAccountCurrency = true,
                expectNullReference = true
            )
        ),
        ParserTestCase(
            name = "Credit card purchase in dollars keeps the card in EGP",
            message = "خصم 12.50 دولار  من بطاقة ***4321 في 15/03 TEST STREAMING  الرصيد المتاح جم 9,100.00 يمكنك متابعة معاملات بطاقتك من خلال banki Mobile",
            sender = "CA-Egypt",
            expected = ExpectedTransaction(
                amount = BigDecimal("12.50"),
                currency = "USD",
                type = TransactionType.CREDIT,
                merchant = "TEST STREAMING",
                accountLast4 = "4321",
                creditLimit = BigDecimal("9100.00"),
                isFromCard = true,
                accountCurrency = "EGP",
                reportedAvailableCredit = ParsedAvailableCredit(BigDecimal("9100.00"), "EGP"),
                expectNullBalance = true
            )
        ),
        ParserTestCase(
            name = "Account purchase reports the account's balance",
            message = "خصم 80.00 جم  من حساب ***8765 فى 15/03 TEST CAFE   00001  Z الرصيد المتاح جم 1,920.00 يمكنك متابعة معاملات بطاقتك من خلال banki Mobile",
            sender = "CA-Egypt",
            expected = ExpectedTransaction(
                amount = BigDecimal("80.00"),
                currency = "EGP",
                type = TransactionType.EXPENSE,
                merchant = "TEST CAFE 00001 Z",
                accountLast4 = "8765",
                balance = BigDecimal("1920.00"),
                isFromCard = false,
                expectNullAccountCurrency = true,
                expectNullReportedAvailableCredit = true
            )
        ),
        ParserTestCase(
            name = "Account purchase in dollars, balance quoted in EGP",
            message = "خصم 20.00 دولار  من حساب ***8765 فى 15/03 TEST BOOKS الرصيد المتاح جم 1,100.00 يمكنك متابعة معاملات بطاقتك من خلال banki Mobile",
            sender = "CA-Egypt",
            expected = ExpectedTransaction(
                amount = BigDecimal("20.00"),
                currency = "USD",
                type = TransactionType.EXPENSE,
                merchant = "TEST BOOKS",
                accountLast4 = "8765",
                balance = BigDecimal("1100.00"),
                isFromCard = false,
                accountCurrency = "EGP"
            )
        ),
        ParserTestCase(
            name = "Alert service fee",
            message = "خصم 2.50 جم  من حساب ***8765 في  15/03 رسوم خدمة رسائل التنبيه",
            sender = "CA-Egypt",
            expected = ExpectedTransaction(
                amount = BigDecimal("2.50"),
                currency = "EGP",
                type = TransactionType.EXPENSE,
                merchant = "رسوم خدمة رسائل التنبيه",
                accountLast4 = "8765",
                isFromCard = false,
                expectNullBalance = true
            )
        ),
        ParserTestCase(
            name = "Dollar debit that quotes no balance leaves the account currency open",
            message = "خصم 100.00 دولار  من حساب  ***2468  فى  15/03 11:00 - banki Mobile",
            sender = "CA-Egypt",
            expected = ExpectedTransaction(
                amount = BigDecimal("100.00"),
                currency = "USD",
                type = TransactionType.EXPENSE,
                merchant = "banki Mobile",
                accountLast4 = "2468",
                isFromCard = false,
                expectNullBalance = true,
                expectNullAccountCurrency = true
            )
        ),
        ParserTestCase(
            name = "ATM withdrawal is named so the app sees cash taken out",
            message = "تم خصم 1500.00 جم من حساب ***8765 يوم 15/03  - سحب banki ATM  يمكنك متابعة معاملات بطاقتك من خلال banki Mobile الرصيد المتاح جم 420.00",
            sender = "CA-Egypt",
            expected = ExpectedTransaction(
                amount = BigDecimal("1500.00"),
                currency = "EGP",
                type = TransactionType.EXPENSE,
                merchant = "banki ATM",
                accountLast4 = "8765",
                balance = BigDecimal("420.00"),
                isFromCard = false,
                expectNullAccountCurrency = true
            )
        ),
        ParserTestCase(
            name = "Debit at a branch",
            message = "تم خصم 7000.00 جم من حساب ***8765 يوم 15/03 11:00  - من خلال فرع",
            sender = "CA-Egypt",
            expected = ExpectedTransaction(
                amount = BigDecimal("7000.00"),
                currency = "EGP",
                type = TransactionType.EXPENSE,
                merchant = "من خلال فرع",
                accountLast4 = "8765",
                isFromCard = false,
                expectNullBalance = true
            )
        ),
        ParserTestCase(
            name = "Salary received",
            message = "تم اضافة 12000.00 جم إلى حساب ***8765 يوم 15/03 09:00  - تحويل مرتبات",
            sender = "CA-Egypt",
            expected = ExpectedTransaction(
                amount = BigDecimal("12000.00"),
                currency = "EGP",
                type = TransactionType.INCOME,
                merchant = "تحويل مرتبات",
                accountLast4 = "8765",
                isFromCard = false,
                expectNullBalance = true
            )
        ),
        ParserTestCase(
            name = "Transfer received through the bank's app",
            message = "تم تحويل 1000.00 جم إلى حساب ***8765 يوم 15/03 10:30 - banki Mobile",
            sender = "CA-Egypt",
            expected = ExpectedTransaction(
                amount = BigDecimal("1000.00"),
                currency = "EGP",
                type = TransactionType.INCOME,
                merchant = "banki Mobile",
                accountLast4 = "8765",
                isFromCard = false,
                expectNullBalance = true
            )
        ),
        ParserTestCase(
            name = "InstaPay transfer sent",
            message = "Your card/account 8765 was debited by EGP1,250.00 on 15/03 11:58 - IPN transfer to TEST P****** N*** ref 0a1b2c3d. For details check banki Mobile",
            sender = "CA-Egypt",
            expected = ExpectedTransaction(
                amount = BigDecimal("1250.00"),
                currency = "EGP",
                type = TransactionType.EXPENSE,
                merchant = "TEST P****** N***",
                reference = "0a1b2c3d",
                accountLast4 = "8765",
                isFromCard = false,
                expectNullBalance = true
            )
        ),
        ParserTestCase(
            name = "InstaPay payment",
            message = "Your card/account 8765 was debited by EGP15.00 on 15/03 11:58 - IPN payment Mobile R******* ref 2c3d4e5f. For details check banki Mobile",
            sender = "CA-Egypt",
            expected = ExpectedTransaction(
                amount = BigDecimal("15.00"),
                currency = "EGP",
                type = TransactionType.EXPENSE,
                merchant = "Mobile R*******",
                reference = "2c3d4e5f",
                accountLast4 = "8765",
                isFromCard = false
            )
        ),
        ParserTestCase(
            name = "InstaPay transfer received from an Arabic name",
            message = "Your card/account 8765 was credited by EGP50.00 on 15/03 11:58 - IPN transfer from تجربة ا*** ref 1b2c3d4e. For details check banki Mobile",
            sender = "CA-Egypt",
            expected = ExpectedTransaction(
                amount = BigDecimal("50.00"),
                currency = "EGP",
                type = TransactionType.INCOME,
                merchant = "تجربة ا***",
                reference = "1b2c3d4e",
                accountLast4 = "8765",
                isFromCard = false
            )
        ),
        ParserTestCase(
            name = "Invisible marks around and inside the numbers",
            message = "\u200Fخصم \u202A245\u200B.50\u202C جم  من بطاقة \u200E***43\u200B21\u200F في \u206615/03\u2069 TEST MARKET\u061C الرصيد المتاح جم \u200E9,754.50 يمكنك متابعة معاملات بطاقتك",
            sender = "CA-Egypt",
            expected = ExpectedTransaction(
                amount = BigDecimal("245.50"),
                currency = "EGP",
                type = TransactionType.CREDIT,
                merchant = "TEST MARKET",
                accountLast4 = "4321",
                creditLimit = BigDecimal("9754.50"),
                isFromCard = true
            )
        )
    )

    /** Messages from the same sender that must not become transactions. */
    private val ignored = listOf(
        "Declined, technical fault" to
            "لم يتم خصم 300.00 جم من  بطاقه  ***4321 -15/03 - TEST SHOP عطل فنى-يرجى المحاوله لاحقا",
        "Declined, technical fault, with direction marks" to
            "لم ي\u200Fتم \u200Fخصم 300.00 جم من  بطاقه  ***4321 -15/03 - TEST SHOP عطل فنى-يرجى المحاوله لاحقا",
        "Declined, over the usage limit" to
            "تم رفض معاملة 300.00 من بطاقه ***4321 فى 15/03 11:00- TEST SHOP لتخطي حد الاستخدام المسموح",
        "Declined, wrong PIN" to
            "تم رفض معاملة300.00 جم من بطاقه ***4321 - 15/03 11:00–رقم سرى غيرصحيح",
        "Card payment reminder" to
            "يرجى سداد 500.00 جم كحد ادنى من9000.00جم مديونية الشهر لبطاقة4321 قبل25-03للمزيد ادخل على بنكي موبايل تجاهل الرسالة فى حالة السداد",
        "Payment code with an amount" to
            "Please use the below code 000000 to confirm a payment of EGP 300.00",
        "Money paid into the credit card is a bill payment, not income" to
            "أضيف 3000.00 جم إلى بطاقتك ***4321 يوم 15/03 11:20 - خدمات الكترونية"
    )

    @TestFactory
    fun `credit agricole egypt parser handles every shape`(): List<DynamicTest> =
        ParserTestUtils.runTestSuite(
            parser = CreditAgricoleEgyptParser(),
            testCases = transactions,
            handleCases = senders.map { it to true } +
                listOf("CA", "CIB", "Banque Misr", "HDB t 19995", "EGYPT POST").map { it to false },
            suiteName = "Credit Agricole Egypt"
        )

    @TestFactory
    fun `credit agricole egypt parser ignores non-transactions`(): List<DynamicTest> =
        ParserTestUtils.runTestSuite(
            CreditAgricoleEgyptParser(),
            ignored.map { (name, message) ->
                ParserTestCase(name = name, message = message, sender = "CA-Egypt", shouldParse = false)
            }
        )

    @TestFactory
    fun `factory routes CA-Egypt to credit agricole egypt`(): List<DynamicTest> {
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
                sender = "CA-Egypt",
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
