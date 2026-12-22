package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.ParsedAvailableCredit
import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.test.ExpectedTransaction
import com.pennywiseai.parser.core.test.ParserTestCase
import com.pennywiseai.parser.core.test.ParserTestUtils
import com.pennywiseai.parser.core.test.SimpleTestCase
import org.junit.jupiter.api.*
import java.math.BigDecimal

class CIBEgyptParserTest {
    @TestFactory
    fun `CIB availability uses only the verified card purchase and EGP field`(): List<DynamicTest> {
        val card = "Your credit card ending with#1234 was charged for USD 20.00 at TEST SHOP on 01/01/30 at 10:00."
        val label = "Card available limit is"
        fun expected(type: TransactionType) = ExpectedTransaction(
            amount = BigDecimal("20.00"), currency = "USD", type = type,
            accountLast4 = "1234", expectNullReportedAvailableCredit = true
        )
        val cases = listOf(
            "bare limit" to "$card Credit limit is EGP 1,000.00",
            "different limit currency" to "$card $label USD 1,000.00",
            "ambiguous currency" to "$card $label EGP 1,000.00 USD",
            "missing currency" to "$card $label 1,000.00",
            "malformed amount" to "$card $label EGP 10,00.00",
            "duplicate label" to "$card $label EGP 1,000.00. $label EGP 2,000.00",
            "debit card" to card.replace("credit card", "debit card") + " $label EGP 1,000.00"
        )
        return ParserTestUtils.runTestSuite(CIBEgyptParser(), cases.map { (name, message) ->
            // A debit card spends the account's money; only a credit card charge is CREDIT.
            val type = if (name == "debit card") TransactionType.EXPENSE else TransactionType.CREDIT
            ParserTestCase(name, message, "CIB", expected(type))
        })
    }

    @TestFactory
    fun `test CIB Egypt Parser comprehensive test suite`(): List<DynamicTest> {
        val parser = CIBEgyptParser()

        ParserTestUtils.printTestHeader(
            parserName = "CIB (Commercial International Bank) Egypt",
            bankName = parser.getBankName(),
            currency = parser.getCurrency()
        )

        val testCases = listOf(
            // Test case 1: Credit card charge (user example)
            ParserTestCase(
                name = "Credit Card Charge - User Example",
                message = "Your credit card ending with#8016 was charged for EGP 118.00 at SAOOD MARKET on 24/11/25  at 18:27. Card available limit is EGP  10000.21. For more details, please visit https://cib.eg/mb",
                sender = "CIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("118.00"),
                    currency = "EGP",
                    type = TransactionType.CREDIT,
                    merchant = "SAOOD MARKET",
                    accountLast4 = "8016",
                    isFromCard = true,
                    reportedAvailableCredit = ParsedAvailableCredit(BigDecimal("10000.21"), "EGP")
                )
            ),

            // Test case 2: Credit card refund (user example)
            ParserTestCase(
                name = "Credit Card Refund - User Example",
                message = "The transaction on your credit card#8016  from ORACLE IRELAND  with EUR .93 on 15/11/25  at 05:14 has been refunded. Please try again. Thank you",
                sender = "CIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("0.93"),
                    currency = "EUR",
                    type = TransactionType.INCOME,
                    merchant = "ORACLE IRELAND",
                    accountLast4 = "8016",
                    isFromCard = true
                )
            ),

            // Test case 3: Large amount transaction
            ParserTestCase(
                name = "Large Amount Transaction",
                message = "Your credit card ending with#1234 was charged for EGP 1,500.00 at CARREFOUR EGYPT on 10/12/25  at 14:30. Card available limit is EGP  25000.00. For more details, please visit https://cib.eg/mb",
                sender = "CIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("1500.00"),
                    currency = "EGP",
                    type = TransactionType.CREDIT,
                    merchant = "CARREFOUR EGYPT",
                    accountLast4 = "1234",
                    isFromCard = true
                )
            ),

            // Test case 4: USD transaction
            ParserTestCase(
                name = "USD Transaction",
                message = "Your credit card ending with#5678 was charged for USD 99.99 at AMAZON on 05/01/26  at 09:15. Card available limit is EGP  15000.50. For more details, please visit https://cib.eg/mb",
                sender = "CIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("99.99"),
                    currency = "USD",
                    type = TransactionType.CREDIT,
                    merchant = "AMAZON",
                    accountLast4 = "5678",
                    isFromCard = true,
                    // The card settles in EGP, so a USD charge must not make it a USD account.
                    accountCurrency = "EGP",
                    reportedAvailableCredit = ParsedAvailableCredit(BigDecimal("15000.50"), "EGP")
                )
            ),

            // A debit card charge spends the linked account's money: EXPENSE, even when
            // the merchant's name contains "credit card".
            ParserTestCase(
                name = "Debit Card Charge - merchant named like a credit card",
                message = "Your debit card ending with#4321 was charged for EGP 20.00 at CREDIT CARD SERVICES on 01/01/30  at 10:00.",
                sender = "CIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("20.00"),
                    currency = "EGP",
                    type = TransactionType.EXPENSE,
                    accountLast4 = "4321",
                    isFromCard = true,
                    expectNullAccountCurrency = true
                )
            ),

            // Extra spacing in "credit  card" still names a credit card.
            ParserTestCase(
                name = "Credit Card Charge - extra spacing",
                message = "Your credit  card ending with#1234 was charged for EGP 75.00 at TEST SHOP on 01/01/30  at 10:00.",
                sender = "CIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("75.00"),
                    currency = "EGP",
                    type = TransactionType.CREDIT,
                    merchant = "TEST SHOP",
                    accountLast4 = "1234",
                    isFromCard = true,
                    expectNullAccountCurrency = true
                )
            ),

            // A dot in the merchant ("NETFLIX.COM") used to leave it unknown.
            ParserTestCase(
                name = "Credit Card Charge - merchant with a dot",
                message = "Your credit card #1234 was charged for EGP 99.99 at NETFLIX.COM on 01/01/30  at 10:00. Available limit is  10000.00 and the available international limit to use is EGP 5000",
                sender = "CIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("99.99"),
                    currency = "EGP",
                    type = TransactionType.CREDIT,
                    merchant = "NETFLIX.COM",
                    accountLast4 = "1234",
                    isFromCard = true
                )
            ),
            ParserTestCase(
                name = "Credit Card Charge - dotted web merchant",
                message = "Your credit card #1234 was charged for USD 9.99 at WWW.TEST-SHOP.COM on 01/01/30  at 10:00. Available limit is  10000.00 and the available international limit to use is EGP 5000",
                sender = "CIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("9.99"),
                    currency = "USD",
                    type = TransactionType.CREDIT,
                    merchant = "WWW.TEST-SHOP.COM",
                    accountLast4 = "1234",
                    isFromCard = true
                )
            ),

            // A dot before a space ends the sentence: the name must not run on to a
            // later "on <date>".
            ParserTestCase(
                name = "Credit Card Charge - merchant does not cross a sentence",
                message = "Your credit card #1234 was charged for EGP 50.00 at TEST SHOP. Ref 000000 on 01/01/30  at 10:00.",
                sender = "CIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("50.00"),
                    currency = "EGP",
                    type = TransactionType.CREDIT,
                    accountLast4 = "1234",
                    isFromCard = true,
                    expectNullMerchant = true
                )
            ),

            // Only the "at" after the charge counts: a later sentence's "at <name> on
            // <date>" must not become the merchant.
            ParserTestCase(
                name = "Credit Card Charge - later sentence does not supply the merchant",
                message = "Your credit card #1234 was charged for EGP 50.00 at TEST SHOP. Visit us at HELP.DESK on 01/01/30",
                sender = "CIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("50.00"),
                    currency = "EGP",
                    type = TransactionType.CREDIT,
                    accountLast4 = "1234",
                    isFromCard = true,
                    expectNullMerchant = true
                )
            ),

            ParserTestCase(
                name = "Credit Card Charge - a later sentence's merchant is not used when the charge has none",
                message = "Your credit card #1234 was charged for EGP 50.00. Visit us at HELP.DESK on 01/01/30",
                sender = "CIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("50.00"),
                    currency = "EGP",
                    type = TransactionType.CREDIT,
                    accountLast4 = "1234",
                    isFromCard = true,
                    expectNullMerchant = true
                )
            ),

            // A very long name must not overflow the regex engine's stack.
            ParserTestCase(
                name = "Credit Card Charge - very long merchant name",
                message = "Your credit card #1234 was charged for EGP 50.00 at ${"A".repeat(5000)} on 01/01/30  at 10:00.",
                sender = "CIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("50.00"),
                    currency = "EGP",
                    type = TransactionType.CREDIT,
                    merchant = "A".repeat(5000),
                    accountLast4 = "1234",
                    isFromCard = true
                )
            ),

            // A cheque drawn at a branch: the trailing dot of "BR." is dropped.
            ParserTestCase(
                name = "Account cheque - branch name with dots",
                message = "Your EGP account No ********1234 was charged for EGP 1000.00 being check No 000000000 at C.I.B SAMPLE BR. on 01 OCT 2030",
                sender = "CIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("1000.00"),
                    currency = "EGP",
                    type = TransactionType.EXPENSE,
                    merchant = "C.I.B SAMPLE BR",
                    accountLast4 = "1234"
                )
            ),

            // Test case 5: Refund with larger amount
            ParserTestCase(
                name = "Refund Transaction",
                message = "The transaction on your credit card#9876  from NETFLIX  with USD 15.99 on 20/11/25  at 12:00 has been refunded. Please try again. Thank you",
                sender = "CIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("15.99"),
                    currency = "USD",
                    type = TransactionType.INCOME,
                    merchant = "NETFLIX",
                    accountLast4 = "9876",
                    isFromCard = true
                )
            ),

            // Negative test cases - should NOT parse

            ParserTestCase(
                name = "OTP Message (Should Not Parse)",
                message = "Your CIB OTP is 123456. Do not share this code with anyone. Valid for 5 minutes.",
                sender = "CIB",
                shouldParse = false
            ),
            ParserTestCase(
                name = "OTP split by a direction mark - Should Not Parse",
                message = "O\u200FTP 000000 لتأكيد العملية: تم خصم مبلغ EGP 100.00 من حساب ********1234",
                sender = "CIB",
                shouldParse = false
            ),

            ParserTestCase(
                name = "Promotional Message (Should Not Parse)",
                message = "CIB: Enjoy 10% cashback on all purchases this weekend! Terms and conditions apply.",
                sender = "CIB",
                shouldParse = false
            ),

            ParserTestCase(
                name = "Account Balance (Should Not Parse)",
                message = "Your CIB account balance is EGP 50,000.00 as of 24/11/25.",
                sender = "CIB",
                shouldParse = false
            )
        )

        val handleCases: List<Pair<String, Boolean>> = listOf(
            "CIB" to true,
            "cib" to true,
            "EG-CIB" to true,
            "EG-CIB-B" to true,
            "HDFC" to false,
            "SBI" to false,
            "FAB" to false,
            "" to false
        )

        return ParserTestUtils.runTestSuite(
            parser,
            testCases,
            handleCases,
            "CIB Egypt Parser Tests"
        )
    }

    @TestFactory
    fun `CIB Egypt parses Arabic account and card templates`(): List<DynamicTest> {
        val parser = CIBEgyptParser()

        val testCases = listOf(
            ParserTestCase(
                name = "InstaPay (IPN) debit to a named recipient",
                message = "يرجى العلم أنه تم خصم مبلغ EGP 2500.00 من حساب ********1234 عبر شبكة المدفوعات اللحظية (IPN) من خلال خدمات الإنترنت البنكية بتاريخ 05-01-2026 14:30 إلى JOHN DOE برقم مرجعي FT26005ABCD1 للمزيد، يرجي الاتصال بـ 19666.",
                sender = "CIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("2500.00"),
                    currency = "EGP",
                    type = TransactionType.EXPENSE,
                    merchant = "JOHN DOE",
                    reference = "FT26005ABCD1",
                    accountLast4 = "1234",
                    isFromCard = false,
                    expectNullAccountCurrency = true
                )
            ),
            ParserTestCase(
                name = "Instant transfer received from a named sender",
                message = "يرجى العلم انه تم تنفيذ تحويل لحظي بمبلغ 1500.00 جم إلى حسابك المنتهي بـ ********5678 من JANE DOE برقم مرجعي a1b2c3d4 بتاريخ 05-01-2026 18:21 للمزيد، برجاء الاتصال بـ 19666",
                sender = "CIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("1500.00"),
                    currency = "EGP",
                    type = TransactionType.INCOME,
                    merchant = "JANE DOE",
                    reference = "a1b2c3d4",
                    accountLast4 = "5678",
                    isFromCard = false,
                    expectNullAccountCurrency = true
                )
            ),
            ParserTestCase(
                name = "Instant transfer sent (no recipient named)",
                message = "يرجى العلم انه تم تنفيذ تحويل لحظي بمبلغ 3000.00 جم من حسابك المنتهي بـ ********1234 برقم مرجعي b2c3d4e5 بتاريخ 06-01-2026 21:30 للمزيد، برجاء الاتصال بـ 19666",
                sender = "CIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("3000.00"),
                    currency = "EGP",
                    type = TransactionType.EXPENSE,
                    merchant = "InstaPay Transfer",
                    reference = "b2c3d4e5",
                    accountLast4 = "1234",
                    isFromCard = false
                )
            ),
            ParserTestCase(
                name = "Instant purchase with available balance",
                message = "يرجى العلم انه تم تنفيذ عملية شراء لحظي من حسابك المنتهي بـ ********1234 بمبلغ 50.00 جم من Mobile Recharge برقم مرجعي c3d4e5f6 بتاريخ 07-01-2026 19:11 الرصيد المتاح 12500.75 جم للمزيد، برجاء الاتصال بـ 19666.",
                sender = "CIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("50.00"),
                    currency = "EGP",
                    type = TransactionType.EXPENSE,
                    merchant = "Mobile Recharge",
                    reference = "c3d4e5f6",
                    accountLast4 = "1234",
                    balance = BigDecimal("12500.75"),
                    isFromCard = false
                )
            ),
            ParserTestCase(
                name = "Credit card refund credited",
                message = "لقد تم رد EGP450.00 على بطاقتكم الائتمانية المنتهية بـ# 4321 من Amazon Marketpl>  . يرجى ملاحظة أن هذا المبلغ سيتم إضافته إلى رصيد بطاقتك ولا يتم اعتباره بمثابة دفعة للمديونيات المستحقة لهذا الشهر.",
                sender = "CIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("450.00"),
                    currency = "EGP",
                    type = TransactionType.INCOME,
                    merchant = "Amazon Marketpl",
                    accountLast4 = "4321",
                    isFromCard = true,
                    expectNullAccountCurrency = true
                )
            ),
            ParserTestCase(
                name = "Foreign-currency credit card refund keeps the card in EGP",
                message = "لقد تم رد USD15.99 على بطاقتكم الائتمانية المنتهية بـ# 4321 من NETFLIX.COM . يرجى ملاحظة أن هذا المبلغ سيتم إضافته إلى رصيد بطاقتك ولا يتم اعتباره بمثابة دفعة للمديونيات المستحقة لهذا الشهر.",
                sender = "CIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("15.99"),
                    currency = "USD",
                    type = TransactionType.INCOME,
                    merchant = "NETFLIX.COM",
                    accountLast4 = "4321",
                    isFromCard = true,
                    accountCurrency = "EGP"
                )
            ),
            ParserTestCase(
                name = "Debit card ATM withdrawal with available balance",
                message = "تم سحب مبلغ  EGP 2000.00  من بطاقة الخصم المباشر المنتهية بـ **8765 من CIB SAMPLE BR في 08/01/26 20:49 ، الرصيد المتاح EGP 10500.50",
                sender = "CIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("2000.00"),
                    currency = "EGP",
                    type = TransactionType.EXPENSE,
                    merchant = "ATM - CIB SAMPLE BR",
                    accountLast4 = "8765",
                    balance = BigDecimal("10500.50"),
                    isFromCard = true,
                    expectNullAccountCurrency = true
                )
            ),
            ParserTestCase(
                name = "Debit card withdrawal naming no place is an ATM withdrawal",
                message = "تم سحب مبلغ  EGP 500.00  من بطاقة الخصم المباشر المنتهية بـ **1111 في 10/01/26 09:00 ، الرصيد المتاح EGP 1000.00",
                sender = "CIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("500.00"),
                    currency = "EGP",
                    type = TransactionType.EXPENSE,
                    merchant = "ATM Withdrawal",
                    accountLast4 = "1111",
                    balance = BigDecimal("1000.00"),
                    isFromCard = true,
                    expectNullAccountCurrency = true
                )
            ),
            ParserTestCase(
                name = "USD debit card withdrawal follows the linked account currency",
                message = "تم سحب مبلغ  USD 200.00  من بطاقة الخصم المباشر المنتهية بـ **8765 من ATM DUBAI MALL في 09/01/26 11:15 ، الرصيد المتاح USD 1500.00",
                sender = "CIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("200.00"),
                    currency = "USD",
                    type = TransactionType.EXPENSE,
                    merchant = "ATM DUBAI MALL",
                    accountLast4 = "8765",
                    balance = BigDecimal("1500.00"),
                    isFromCard = true,
                    expectNullAccountCurrency = true
                )
            ),
            ParserTestCase(
                name = "Arabic letter mark (U+061C) before the amount is ignored",
                message = "تم خصم مبلغ EGP \u061C100.00 من حساب ********1234 عبر شبكة المدفوعات اللحظية (IPN) بتاريخ 05-01-2026 14:30 إلى JOHN DOE برقم مرجعي FT26005ABCD3",
                sender = "CIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("100.00"),
                    currency = "EGP",
                    type = TransactionType.EXPENSE,
                    merchant = "JOHN DOE",
                    accountLast4 = "1234"
                )
            ),
            ParserTestCase(
                name = "Attached conjunction (وتم) still parses",
                message = "وتم خصم مبلغ EGP 100.00 من حساب ********1234 عبر شبكة المدفوعات اللحظية (IPN) بتاريخ 05-01-2026 14:30 إلى JOHN DOE برقم مرجعي FT26005ABCD2",
                sender = "CIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("100.00"),
                    currency = "EGP",
                    type = TransactionType.EXPENSE,
                    merchant = "JOHN DOE",
                    accountLast4 = "1234"
                )
            ),
            ParserTestCase(
                name = "Arabic debit to a payee containing otp still parses",
                message = "تم خصم مبلغ EGP 100.00 من حساب ********1234 عبر شبكة المدفوعات اللحظية (IPN) بتاريخ 05-01-2026 14:30 إلى HOTPOINT EGYPT برقم مرجعي FT26005ABCD9",
                sender = "CIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("100.00"),
                    currency = "EGP",
                    type = TransactionType.EXPENSE,
                    merchant = "HOTPOINT EGYPT",
                    accountLast4 = "1234"
                )
            ),
        ) + arabicNonTransactions.map { (name, message) ->
            ParserTestCase(name = name, message = message, sender = "CIB", shouldParse = false)
        }

        return ParserTestUtils.runTestSuite(parser, testCases, suiteName = "CIB Egypt Arabic templates")
    }

    @TestFactory
    fun `factory routes CIB Arabic messages to CIB Egypt and drops the rest`(): List<DynamicTest> {
        val routed = listOf(
            "يرجى العلم انه تم تنفيذ تحويل لحظي بمبلغ 1500.00 جم إلى حسابك المنتهي بـ ********5678 من JANE DOE برقم مرجعي a1b2c3d4 بتاريخ 05-01-2026 18:21",
            "تم سحب مبلغ  EGP 2000.00  من بطاقة الخصم المباشر المنتهية بـ **8765 من CIB SAMPLE BR في 08/01/26 20:49 ، الرصيد المتاح EGP 10500.50",
        ).map { message ->
            SimpleTestCase(
                bankName = "CIB Egypt",
                sender = "CIB",
                currency = "EGP",
                message = message,
                description = "Routed to CIB Egypt: ${message.take(40)}"
            )
        }
        val ignored = arabicNonTransactions.map { (name, message) ->
            SimpleTestCase(
                bankName = "CIB Egypt",
                sender = "CIB",
                currency = "EGP",
                message = message,
                shouldParse = false,
                description = "Ignored: $name"
            )
        }
        return ParserTestUtils.runFactoryTestSuite(routed + ignored, "CIB Egypt factory routing")
    }

    private val arabicNonTransactions = listOf(
        "Refund request received (not yet credited)" to
            "تم استلام الطلب لرد مبلغ من NETFLIX.COM بقيمة USD -15.99 وسيتم اضافته للبطاقة الائتمانية # 4321 بمجرد استلام المبلغ من التاجر. للمزيد من التفاصيل http://cib.eg/mb",
        "Declined card transaction" to
            "لقد تم رفض المعاملة من AMAN ELECTRONIC على بطاقتكم الائتمانية المنتهية ب4321 بقيمة 250.00 EGP نظراً لوجود خطأ في إدخال تاريخ انتهاء البطاقة.",
        "Promotion with an amount" to
            "مميزات سفر في انتظارك مع CIB Wealth! استمتع بخصومات تصل إلى ٥٠٠ دولار أمريكي على الحجوزات باستخدم كود العرض EGCIB10. تُطبَّق الشروط والأحكام.",
        "OTP" to "Your OTP is 123456",
        "OTP quoting an Arabic debit clause" to
            "OTP 000000 لتأكيد العملية: تم خصم مبلغ EGP 100.00 من حساب ********1234",
        "Negated debit (لم يكن قد تم خصم)" to
            "لم يكن قد تم خصم مبلغ EGP 100.00 من حساب ********1234 عبر شبكة المدفوعات اللحظية (IPN)",
        "Negated debit (لم يتم خصم)" to
            "لم يتم خصم مبلغ EGP 100.00 من حساب ********1234 عبر شبكة المدفوعات اللحظية (IPN)",
        "Negated instant transfer (لم يتم تنفيذ)" to
            "لم يتم تنفيذ تحويل لحظي بمبلغ 1500.00 جم من حسابك المنتهي بـ ********1234 برقم مرجعي b2c3d4e5",
        "Negated debit with a vowel mark (لم ي\u064Eتم خصم)" to
            "لم ي\u064Eتم خصم مبلغ EGP 100.00 من حساب ********1234 عبر شبكة المدفوعات اللحظية (IPN)",
        "Negated debit with an Arabic letter mark (لم ي\u061Cتم خصم)" to
            "لم ي\u061Cتم خصم مبلغ EGP 100.00 من حساب ********1234 عبر شبكة المدفوعات اللحظية (IPN)",
    )
}
