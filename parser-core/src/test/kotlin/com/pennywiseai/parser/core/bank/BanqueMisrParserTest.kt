package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.test.ExpectedTransaction
import com.pennywiseai.parser.core.test.ParserTestCase
import com.pennywiseai.parser.core.test.ParserTestUtils
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.math.BigDecimal

class BanqueMisrParserTest {

    private val sender = "Banque Misr"

    private val instaPayReceived =
        "تم اضافة مبلغ 2500EGP      الى حساب رقم xxx1234      فى 29-SEP-2026  عن طريق التحويل اللحظي"
    private val instaPaySent =
        "تم تحويل مبلغ 1250EGP      من حساب رقم xxx5678       فى 24-DEC-2025  عن طريق التحويل اللحظي"
    private val ownAccountTransfer =
        "تم تحويل مبلغ 15000.75EGP  من حساب رقم xxx1111      الى حساب رقم xxx2222      فى 01-FEB-2026"
    private val cardPayment =
        "تم تحويل مبلغ 4000EGP      من حساب رقم xxx5678      الى كارت ائتمان / مسبق الدفع فى 03-SEP-2025"
    private val creditCardSpendArabic =
        "عميلنا العزيز، شكرًا لاستخدامكم بطاقة بنك مصر الائتمانية *****4321، تم خصم مبلغ EGP 850 في CAFE - HELIOPOLIS       بتاريخ 12/08/2025، الرصيدالمتاحEGP 24150.50، للاطلاع  اضغط على bnkmsr.com/online"
    private val debitCardSpend =
        "Thank you for using BM card ****1234 now Debited by EGP 499.99 at ONLINE SHOP on 15/07 ,available now EGP 14500.26  For more account info join https://bnkmsr.com/online"

    /** Messages from the same sender that are not transactions and must be ignored. */
    private val nonTransactions = listOf(
        "BM Pay activation" to
            "عميلنا العزيز، تم تفعيل خدمة BM Pay.لمزيد من المعلومات عن الخدمة، يرجى الاتصال على 12345. تُطبق الشروط والأحكام.",
        "English secret code" to
            "Code: 1234 this is a secret code. Don't share this code with anyone.",
        "Debit card maintenance notice" to
            "عميلنا العزيز، يرجى العلم بأنه سيتم إجراء تحديثات على نظام بطاقات الخصم المباشر يوم السبت الموافق 19 سبتمبر 2026، وذلك من الساعة 08:00 صباحاً حتى الساعة 02:00 ظهراً. مما قد يؤثر على استخدام بطاقة الخصم المباشر الخاصة بكم خلال فترة التحديث. شكرًا لتفهمكم.",
        "Declined for insufficient balance" to
            "عزيزي عميل بنك مصر، تم رفض المعاملة نظرًا لعدم كفاية الرصيد بطاقة ****1234 في ONLINE SHOP، لمزيد من المعلومات عن الحساب، تفضل بزيارة الرابط التالي https://bnkmsr.com/online",
        "Payment OTP with an amount" to
            "عميلنا العزيز، برجاء عدم الافصاح عن الكود OTP: 12345 الصالح لمره واحدة لإتمام معاملة الدفع بمبلغ EGP 5.20 من ONLINE SHOP بطاقة رقم xxxx-xxxx-xxxx-1234 و عدم مشاركته مع أي طرف بأي وسيلة كانت.",
        "Bilingual secret code" to
            "هذا الرقم سري للغاية الرجاء عدم مشاركته مع أي شخص\nThis code is strictly confidential, please don’t share it with anyone\ncode: 1234",
        "Registration code" to
            "Please use 123456 to complete the registration of your account.",
        "Credit card issued" to
            "عميلنا العزيز، نفيدكم بإصدار البطاقة الائتمانية الخاصة بكم بحد ائتماني 50000 وسيتم إرسالها مجاناً لعنوانكم المسجل طرفنا عن طريق شركة ABS تطبق الشروط والأحكام",
        "Arabic payment OTP with an amount" to
            "عميلنا العزيز : برجاء عدم الافصاح عن الكود 12345 الصالح لمره واحدة لاتمام معاملة الدفع بمبلغ EGP 24.44 من \"ONLINE SHOP\" بطاقة رقم xxxx-xxxx-xxxx-1234 و عدم مشاركته مع أى طرف بأى وسيلة كانت .",
        "Short OTP" to
            "BM OTP : 12345",
        "Credit card statement issued" to
            "Dear customer, your card ****4321 statement is issued with total EGP 8500 , minimum due is EGP 425.00 , due before 26/09/2025 For more info, https://bnkmsr.com/online or call 12345",
        "Negated credit (was not added)" to
            "لم يتم اضافة مبلغ 2500EGP      الى حساب رقم xxx1234      فى 29-SEP-2026  عن طريق التحويل اللحظي",
        "Negated transfer with a vowel mark" to
            "لم يَتم تحويل مبلغ 1250EGP      من حساب رقم xxx5678       فى 24-DEC-2025  عن طريق التحويل اللحظي",
        "Negated transfer with an Arabic letter mark" to
            "لم ي\u061Cتم تحويل مبلغ 1250EGP      من حساب رقم xxx5678       فى 24-DEC-2025  عن طريق التحويل اللحظي",
        "Negated past with a vowel mark" to
            "لم ي\u064Eكن قد تم تحويل مبلغ 1250EGP      من حساب رقم xxx5678       فى 24-DEC-2025",
        "Negated past (had not been transferred)" to
            "لم يكن قد تم تحويل مبلغ 1250EGP      من حساب رقم xxx5678       فى 24-DEC-2025"
    )

    @TestFactory
    fun `banque misr parser handles account notices`(): List<DynamicTest> {
        val parser = BanqueMisrParser()

        val cases = listOf(
            ParserTestCase(
                name = "InstaPay transfer received",
                message = "تم اضافة مبلغ 2500EGP      الى حساب رقم xxx1234      فى 29-SEP-2026  عن طريق التحويل اللحظي",
                sender = "Banque Misr",
                expected = ExpectedTransaction(
                    amount = BigDecimal("2500"),
                    currency = "EGP",
                    type = TransactionType.INCOME,
                    merchant = "InstaPay Transfer",
                    accountLast4 = "1234",
                    isFromCard = false,
                    expectNullAccountCurrency = true
                )
            ),
            ParserTestCase(
                name = "InstaPay transfer received with the conjunction attached",
                message = "وتم اضافة مبلغ 150EGP         الى حساب رقم xxx1234      فى 16-SEP-2024  عن طريق التحويل اللحظي",
                sender = "Banque Misr",
                expected = ExpectedTransaction(
                    amount = BigDecimal("150"),
                    currency = "EGP",
                    type = TransactionType.INCOME,
                    merchant = "InstaPay Transfer",
                    accountLast4 = "1234"
                )
            ),
            ParserTestCase(
                name = "InstaPay transfer received with a direction mark before the amount",
                message = "تم اضافة مبلغ \u200F2500EGP      الى حساب رقم xxx1234      فى 29-SEP-2026  عن طريق التحويل اللحظي",
                sender = "Banque Misr",
                expected = ExpectedTransaction(
                    amount = BigDecimal("2500"),
                    currency = "EGP",
                    type = TransactionType.INCOME,
                    merchant = "InstaPay Transfer",
                    accountLast4 = "1234"
                )
            ),
            ParserTestCase(
                name = "InstaPay transfer sent",
                message = "تم تحويل مبلغ 1250EGP      من حساب رقم xxx5678       فى 24-DEC-2025  عن طريق التحويل اللحظي",
                sender = "Banque Misr",
                expected = ExpectedTransaction(
                    amount = BigDecimal("1250"),
                    currency = "EGP",
                    type = TransactionType.EXPENSE,
                    merchant = "InstaPay Transfer",
                    accountLast4 = "5678",
                    expectNullAccountCurrency = true
                )
            ),
            ParserTestCase(
                name = "InstaPay transfer sent with decimals",
                message = "تم تحويل مبلغ 32500.80EGP  من حساب رقم xxx5678       فى 29-DEC-2025  عن طريق التحويل اللحظي",
                sender = "Banque Misr",
                expected = ExpectedTransaction(
                    amount = BigDecimal("32500.80"),
                    currency = "EGP",
                    type = TransactionType.EXPENSE,
                    merchant = "InstaPay Transfer",
                    accountLast4 = "5678"
                )
            ),
            ParserTestCase(
                name = "Transfer between two own accounts records both legs",
                message = "تم تحويل مبلغ 15000.75EGP  من حساب رقم xxx1111      الى حساب رقم xxx2222      فى 01-FEB-2026",
                sender = "Banque Misr",
                expected = ExpectedTransaction(
                    amount = BigDecimal("15000.75"),
                    currency = "EGP",
                    type = TransactionType.TRANSFER,
                    merchant = "Account Transfer",
                    accountLast4 = "1111",
                    fromAccount = "1111",
                    toAccount = "2222"
                )
            ),
            ParserTestCase(
                name = "Transfer to an IBAN",
                message = "تم تحويل مبلغ 7500EGP      من حساب رقم xxx5678      الى حساب رقم    EG120001000200030004000509876 فى 23-JUL-2025          1234567890123",
                sender = "Banque Misr",
                expected = ExpectedTransaction(
                    amount = BigDecimal("7500"),
                    currency = "EGP",
                    type = TransactionType.EXPENSE,
                    merchant = "Transfer to IBAN ****9876",
                    accountLast4 = "5678"
                )
            ),
            ParserTestCase(
                name = "Payment from an account to a credit / prepaid card",
                message = "تم تحويل مبلغ 4000EGP      من حساب رقم xxx5678      الى كارت ائتمان / مسبق الدفع فى 03-SEP-2025",
                sender = "Banque Misr",
                expected = ExpectedTransaction(
                    amount = BigDecimal("4000"),
                    currency = "EGP",
                    type = TransactionType.TRANSFER,
                    merchant = "Credit Card Payment",
                    accountLast4 = "5678",
                    fromAccount = "5678"
                )
            ),
            ParserTestCase(
                name = "Card payment cancelled returns the money to the account",
                message = "تم الغاء تحويل مبلغ 4000EGP      من حساب رقم xxx5678      الى كارت ائتمان / مسبق الدفع فى 03-SEP-2025",
                sender = "Banque Misr",
                expected = ExpectedTransaction(
                    amount = BigDecimal("4000"),
                    currency = "EGP",
                    type = TransactionType.TRANSFER,
                    merchant = "Card Payment Reversal",
                    accountLast4 = "5678",
                    toAccount = "5678"
                )
            )
        )

        val handleCases = listOf(
            "Banque Misr" to true,
            "BANQUE MISR" to true,
            "BanqueMisr" to true,
            "Banque-Misr" to true,
            "banque_misr" to true,
            "CIB" to false,
            "NBE" to false
        )

        return ParserTestUtils.runTestSuite(parser, cases, handleCases, suiteName = "Banque Misr account notices")
    }

    @TestFactory
    fun `banque misr parser handles card notices`(): List<DynamicTest> {
        val parser = BanqueMisrParser()

        val cases = listOf(
            ParserTestCase(
                name = "Credit card purchase (Arabic)",
                message = "عميلنا العزيز، شكرًا لاستخدامكم بطاقة بنك مصر الائتمانية *****4321، تم خصم مبلغ EGP 850 في CAFE - HELIOPOLIS       بتاريخ 12/08/2025، الرصيدالمتاحEGP 24150.50، للاطلاع  اضغط على bnkmsr.com/online",
                sender = "Banque Misr",
                expected = ExpectedTransaction(
                    amount = BigDecimal("850"),
                    currency = "EGP",
                    type = TransactionType.CREDIT,
                    merchant = "CAFE - HELIOPOLIS",
                    accountLast4 = "4321",
                    creditLimit = BigDecimal("24150.50"),
                    isFromCard = true,
                    expectNullAccountCurrency = true
                )
            ),
            ParserTestCase(
                name = "Credit card deposit (Arabic)",
                message = "شكرا لاستخدامكم بطاقة بنك مصر الائتمانية ****4321   تم ايداع 5000 EGP   فى BM-Online يوم  21/03/2025 متاح الان EGP  29150.50   للمزيد من المعلومات join https://bnkmsr.com/online",
                sender = "Banque Misr",
                expected = ExpectedTransaction(
                    amount = BigDecimal("5000"),
                    currency = "EGP",
                    type = TransactionType.INCOME,
                    merchant = "BM-Online",
                    accountLast4 = "4321",
                    creditLimit = BigDecimal("29150.50"),
                    isFromCard = true,
                    expectNullAccountCurrency = true
                )
            ),
            ParserTestCase(
                name = "Credit card purchase (English)",
                message = "Thank you for using BM credit card *****4321 now debited by EGP 1200 at ONLINE STORE   on 18/03/2025, available now EGP 23950.50 For more info join https://bnkmsr.com/online",
                sender = "Banque Misr",
                expected = ExpectedTransaction(
                    amount = BigDecimal("1200"),
                    currency = "EGP",
                    type = TransactionType.CREDIT,
                    merchant = "ONLINE STORE",
                    accountLast4 = "4321",
                    creditLimit = BigDecimal("23950.50"),
                    isFromCard = true,
                    expectNullAccountCurrency = true
                )
            ),
            ParserTestCase(
                name = "Credit card purchase in USD keeps the card in EGP",
                message = "Thank you for using BM credit card *****4321 now debited by USD 20.00 at STREAMING SERVICE on 18/03/2025, available now EGP 22950.50 For more info join https://bnkmsr.com/online",
                sender = "Banque Misr",
                expected = ExpectedTransaction(
                    amount = BigDecimal("20.00"),
                    currency = "USD",
                    type = TransactionType.CREDIT,
                    merchant = "STREAMING SERVICE",
                    accountLast4 = "4321",
                    creditLimit = BigDecimal("22950.50"),
                    isFromCard = true,
                    accountCurrency = "EGP"
                )
            ),
            ParserTestCase(
                name = "Debit card purchase",
                message = "Thank you for using BM card ****1234 now Debited by EGP 499.99 at ONLINE SHOP on 15/07 ,available now EGP 14500.26  For more account info join https://bnkmsr.com/online",
                sender = "Banque Misr",
                expected = ExpectedTransaction(
                    amount = BigDecimal("499.99"),
                    currency = "EGP",
                    type = TransactionType.EXPENSE,
                    merchant = "ONLINE SHOP",
                    accountLast4 = "1234",
                    balance = BigDecimal("14500.26"),
                    isFromCard = true,
                    expectNullAccountCurrency = true
                )
            ),
            ParserTestCase(
                name = "Debit card purchase in SAR, balance quoted in EGP",
                message = "Thank you for using BM card ****1234 now Debited by SAR 45.00 at COFFEE HOUSE on 15/07 ,available now EGP 14100.10  For more account info join https://bnkmsr.com/online",
                sender = "Banque Misr",
                expected = ExpectedTransaction(
                    amount = BigDecimal("45.00"),
                    currency = "SAR",
                    type = TransactionType.EXPENSE,
                    merchant = "COFFEE HOUSE",
                    accountLast4 = "1234",
                    balance = BigDecimal("14100.10"),
                    isFromCard = true,
                    accountCurrency = "EGP"
                )
            ),
            ParserTestCase(
                name = "ATM withdrawal drops the terminal number",
                message = "Thank you for using BM card ****1234 now debited by EGP 2000 on BM DOWNTOWN ATM-No 12345678 on 12/08, available now EGP 12100.10 .For more account info join bnkmsr.com/online",
                sender = "Banque Misr",
                expected = ExpectedTransaction(
                    amount = BigDecimal("2000"),
                    currency = "EGP",
                    type = TransactionType.EXPENSE,
                    merchant = "BM DOWNTOWN ATM",
                    accountLast4 = "1234",
                    balance = BigDecimal("12100.10"),
                    isFromCard = true,
                    expectNullAccountCurrency = true
                )
            )
        )

        return ParserTestUtils.runTestSuite(parser, cases, suiteName = "Banque Misr card notices")
    }

    @TestFactory
    fun `banque misr parser ignores non-transactions`(): List<DynamicTest> {
        val parser = BanqueMisrParser()
        val cases = nonTransactions.map { (name, message) ->
            ParserTestCase(
                name = name,
                message = message,
                sender = sender,
                expected = null,
                shouldParse = false
            )
        }
        return ParserTestUtils.runTestSuite(parser, cases, suiteName = "Banque Misr non-transactions")
    }

    @TestFactory
    fun `factory routes Banque Misr messages to Banque Misr`(): List<DynamicTest> {
        val routed = listOf(
            instaPayReceived,
            instaPaySent,
            ownAccountTransfer,
            cardPayment,
            creditCardSpendArabic,
            debitCardSpend
        ).map { message ->
            DynamicTest.dynamicTest("Routed to Banque Misr: ${message.take(40)}") {
                val parsed = BankParserFactory.parse(message, sender, 0L)
                assertEquals("Banque Misr", parsed?.bankName)
            }
        }
        val ignored = nonTransactions.map { (name, message) ->
            DynamicTest.dynamicTest("Ignored by every parser: $name") {
                assertNull(BankParserFactory.parse(message, sender, 0L))
            }
        }
        return routed + ignored
    }
}
