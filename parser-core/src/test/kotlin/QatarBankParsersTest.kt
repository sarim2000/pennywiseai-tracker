import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.bank.DohaBankParser
import com.pennywiseai.parser.core.bank.QNBParser
import com.pennywiseai.parser.core.test.ExpectedTransaction
import com.pennywiseai.parser.core.test.ParserTestCase
import com.pennywiseai.parser.core.test.ParserTestUtils
import com.pennywiseai.parser.core.test.SimpleTestCase
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.math.BigDecimal

class QatarBankParsersTest {

    private val qnbCard = "Your credit card has been used for a purchase.\nDetails:\nCard number: 1234\nAmount: QAR 58\nLocation: TEST MERCHANT\nAvailable balance: QAR 553.62.\nKeep using your QNB credit card to enjoy unique benefits.\nIn case the transaction is suspicious Please Call 0000"

    private val qnbWallet = "Your EUR Wallet has been used for a purchase for EUR 9.5 approx. at TEST MERCHANT and the available balance is EUR 4714.41."

    private val dohaKeeta = "QA Visa Infinite card *1234 debited QAR 61 at Keeta QFC LLC QA on 11/27 12:17. Available limit QAR 37806.62 For enquiries call 00000000"

    @TestFactory
    fun `QNB parser handles card and wallet purchases`(): List<DynamicTest> {
        val cases = listOf(
            ParserTestCase(
                name = "Credit card purchase - available balance is the credit limit",
                message = "Your credit card has been used for a purchase.\nDetails:\nCard number: 1234\nAmount: QAR 58\nLocation: TEST MERCHANT\nAvailable balance: QAR 553.62.\nKeep using your QNB credit card to enjoy unique benefits.\nIn case the transaction is suspicious Please Call 0000",
                sender = "QNB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("58"),
                    currency = "QAR",
                    type = TransactionType.CREDIT,
                    merchant = "TEST MERCHANT",
                    accountLast4 = "1234",
                    creditLimit = BigDecimal("553.62"),
                    isFromCard = true
                )
            ),
            ParserTestCase(
                name = "EUR wallet purchase - balance in wallet currency",
                message = "Your EUR Wallet has been used for a purchase for EUR 9.5 approx. at TEST MERCHANT and the available balance is EUR 4714.41.",
                sender = "QNB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("9.5"),
                    currency = "EUR",
                    type = TransactionType.EXPENSE,
                    merchant = "TEST MERCHANT",
                    balance = BigDecimal("4714.41"),
                    isFromCard = false,
                    expectNullAccountCurrency = true
                )
            ),
            ParserTestCase(
                name = "Credit card purchase in USD - limit stays in QAR",
                message = "Your credit card has been used for a purchase.\nDetails:\nCard number: 1234\nAmount: USD 58\nLocation: TEST MERCHANT\nAvailable balance: QAR 553.62.\nKeep using your QNB credit card to enjoy unique benefits.",
                sender = "QNB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("58"),
                    currency = "USD",
                    type = TransactionType.CREDIT,
                    merchant = "TEST MERCHANT",
                    accountLast4 = "1234",
                    creditLimit = BigDecimal("553.62"),
                    accountCurrency = "QAR",
                    isFromCard = true
                )
            ),
            ParserTestCase(
                name = "Declined card purchase is not a transaction",
                message = "Your credit card purchase was declined.\nDetails:\nCard number: 1234\nAmount: QAR 58\nLocation: TEST MERCHANT",
                sender = "QNB",
                shouldParse = false
            ),
            ParserTestCase(
                name = "OTP is not a transaction",
                message = "Your OTP for QNB Mobile is 123456. Do not share it with anyone.",
                sender = "QNB",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Promotional message is not a transaction",
                message = "Get 5% cashback on your QNB credit card this weekend. T&C apply.",
                sender = "QNB",
                shouldParse = false
            )
        )
        val handleChecks = listOf(
            "QNB" to true,
            "qnb" to true,
            "AD-QNB-S" to true,
            "AD_QNB_S" to true,
            "QNBFINANSBANK" to false,
            "DohaBank" to false,
            "UNKNOWN" to false
        )
        return ParserTestUtils.runTestSuite(QNBParser(), cases, handleChecks, "QNB Qatar Parser")
    }

    @TestFactory
    fun `Doha Bank parser handles card debits`(): List<DynamicTest> {
        val cases = listOf(
            ParserTestCase(
                name = "Card debit - trailing country code stripped, available limit not amount",
                message = "QA Visa Infinite card *1234 debited QAR 61 at Keeta QFC LLC QA on 11/27 12:17. Available limit QAR 37806.62 For enquiries call 00000000",
                sender = "DohaBank",
                expected = ExpectedTransaction(
                    amount = BigDecimal("61"),
                    currency = "QAR",
                    type = TransactionType.CREDIT,
                    merchant = "Keeta QFC LLC",
                    accountLast4 = "1234",
                    creditLimit = BigDecimal("37806.62"),
                    isFromCard = true,
                    expectNullAccountCurrency = true
                )
            ),
            ParserTestCase(
                name = "Card debit in USD - limit stays in QAR",
                message = "QA Visa Infinite card *1234 debited USD 61 at TEST MERCHANT US on 11/27 12:17. Available limit QAR 37806.62 For enquiries call 00000000",
                sender = "DohaBank",
                expected = ExpectedTransaction(
                    amount = BigDecimal("61"),
                    currency = "USD",
                    type = TransactionType.CREDIT,
                    merchant = "TEST MERCHANT",
                    accountLast4 = "1234",
                    creditLimit = BigDecimal("37806.62"),
                    accountCurrency = "QAR",
                    isFromCard = true
                )
            ),
            ParserTestCase(
                name = "Card debit - multi-word merchant",
                message = "QA Visa Infinite card *1234 debited QAR 22 at SUNLIFE PHARMACY AL NOOR QA on 11/27 08:31. Available limit QAR 31554.62 For enquiries call 00000000",
                sender = "DohaBank",
                expected = ExpectedTransaction(
                    amount = BigDecimal("22"),
                    currency = "QAR",
                    type = TransactionType.CREDIT,
                    merchant = "SUNLIFE PHARMACY AL NOOR",
                    accountLast4 = "1234",
                    creditLimit = BigDecimal("31554.62"),
                    isFromCard = true
                )
            ),
            ParserTestCase(
                name = "OTP is not a transaction",
                message = "123456 is your OTP for Doha Bank card *1234. Do not share it with anyone.",
                sender = "DohaBank",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Declined card transaction is not a transaction",
                message = "Your Visa Infinite card *1234 transaction of QAR 61 at TEST MERCHANT QA on 11/27 12:17 was declined.",
                sender = "DohaBank",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Promotional message is not a transaction",
                message = "Enjoy 10% cashback on your Doha Bank card this weekend. T&C apply.",
                sender = "DohaBank",
                shouldParse = false
            )
        )
        val handleChecks = listOf(
            "DohaBank" to true,
            "DOHABANK" to true,
            "Doha Bank" to true,
            "QNB" to false,
            "UNKNOWN" to false
        )
        return ParserTestUtils.runTestSuite(DohaBankParser(), cases, handleChecks, "Doha Bank Parser")
    }

    @TestFactory
    fun `factory routes Qatar senders`(): List<DynamicTest> = ParserTestUtils.runFactoryTestSuite(
        listOf(
            SimpleTestCase(
                bankName = "QNB Qatar",
                sender = "QNB",
                currency = "QAR",
                message = qnbCard,
                expected = ExpectedTransaction(
                    amount = BigDecimal("58"),
                    currency = "QAR",
                    type = TransactionType.CREDIT,
                    merchant = "TEST MERCHANT"
                ),
                shouldHandle = true
            ),
            SimpleTestCase(
                bankName = "QNB Qatar",
                sender = "QNB",
                currency = "QAR",
                message = qnbWallet,
                expected = ExpectedTransaction(
                    amount = BigDecimal("9.5"),
                    currency = "EUR",
                    type = TransactionType.EXPENSE,
                    merchant = "TEST MERCHANT"
                ),
                shouldHandle = true
            ),
            SimpleTestCase(
                bankName = "Doha Bank",
                sender = "DohaBank",
                currency = "QAR",
                message = dohaKeeta,
                expected = ExpectedTransaction(
                    amount = BigDecimal("61"),
                    currency = "QAR",
                    type = TransactionType.CREDIT,
                    merchant = "Keeta QFC LLC"
                ),
                shouldHandle = true
            )
        ),
        "Qatar factory routing"
    )
}
