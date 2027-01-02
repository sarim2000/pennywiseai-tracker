import com.pennywiseai.parser.core.ParsedAvailableCredit
import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.bank.BSFBankParser
import com.pennywiseai.parser.core.test.ExpectedTransaction
import com.pennywiseai.parser.core.test.ParserTestCase
import com.pennywiseai.parser.core.test.ParserTestUtils
import org.junit.jupiter.api.*
import java.math.BigDecimal

class BSFBankParserTest {

    @TestFactory
    fun `bsf parser handles common cases`(): List<DynamicTest> {
        val parser = BSFBankParser()

        val cases = listOf(
            ParserTestCase(
                name = "Outgoing transfer (debit) — amount not fee",
                message = "عملية حوالة مالية صادرة مقبولة\n" +
                    "خصمت من حساب ****0136\n" +
                    "إلى RECIPIENT NAME****\n" +
                    "بنك إس تي سي\n" +
                    "آيبان ****8287\n" +
                    "القيمة SAR 505.00\n" +
                    "الرسوم SAR 0.58\n" +
                    "في28-07-2026 14:33:53",
                sender = "BSF",
                expected = ExpectedTransaction(
                    amount = BigDecimal("505.00"),
                    currency = "SAR",
                    type = TransactionType.EXPENSE,
                    merchant = "RECIPIENT NAME",
                    reference = "****8287",
                    accountLast4 = "0136"
                )
            ),
            ParserTestCase(
                name = "Incoming transfer (credit)",
                message = "حوالة واردة\n" +
                    "مبلغ: 359.0 SAR\n" +
                    "لـ:SA**********R1******8\n" +
                    "من: ACME TRADING COMPANY\n" +
                    "آيبان: ********************4318\n" +
                    "GULF\n" +
                    "في: 04-08-2026 15:51",
                sender = "BSF",
                expected = ExpectedTransaction(
                    amount = BigDecimal("359.0"),
                    currency = "SAR",
                    type = TransactionType.INCOME,
                    merchant = "ACME TRADING COMPANY",
                    reference = "********************4318"
                )
            ),
            ParserTestCase(
                name = "PoS Purchase — English",
                message = "PoS Purchase SAR 18.50\n" +
                    "Transaction Fees 0.00 \n" +
                    " At SPREAD \n" +
                    "Credit Card *9999 conducted via SAMSUNG Pay \n" +
                    "Outstanding Balance SAR 120.42\n" +
                    " Available Balance SAR 15879.58 \n" +
                    "On 01-01-2027 12:30:00",
                sender = "BSF",
                expected = ExpectedTransaction(
                    amount = BigDecimal("18.50"),
                    currency = "SAR",
                    type = TransactionType.CREDIT,
                    merchant = "SPREAD",
                    accountLast4 = "9999",
                    balance = BigDecimal("120.42"),
                    creditLimit = BigDecimal("15879.58"),
                    reportedAvailableCredit = ParsedAvailableCredit(BigDecimal("15879.58"), "SAR"),
                    isFromCard = true
                )
            ),
            ParserTestCase(
                name = "Online Purchase variant A — English",
                message = "Online Purchase\n" +
                    "Amount: 42.00 SAR\n" +
                    "Exchange Rate: 1.00\n" +
                    "Transaction Fees: 0.00\n" +
                    "At: Sample Store #101\n" +
                    "Country: Saudi Arabia\n" +
                    "Credit Card VISA *9999\n" +
                    "Account: *1234\n" +
                    "Total Amount Due: SAR 200.63\n" +
                    "Remaining Balance: SAR 15799.37\n" +
                    "On: 01-01-2027 13:15:00",
                sender = "BSF",
                expected = ExpectedTransaction(
                    amount = BigDecimal("42.00"),
                    currency = "SAR",
                    type = TransactionType.CREDIT,
                    merchant = "Sample Store #101",
                    accountLast4 = "9999",
                    balance = BigDecimal("200.63"),
                    creditLimit = BigDecimal("15799.37"),
                    reportedAvailableCredit = ParsedAvailableCredit(BigDecimal("15799.37"), "SAR"),
                    isFromCard = true
                )
            ),
            ParserTestCase(
                name = "Online Purchase variant B — English",
                message = "Online Purchase\n" +
                    "SAR 55.00\n" +
                    "At SAMPLE MERCHANT\n" +
                    "Credit Card *9999\n" +
                    "Account *1234\n" +
                    "Total Amount Due SAR 255.35\n" +
                    "Remaining Limit SAR 15744.65\n" +
                    "On 01-01-2027 19:00:00",
                sender = "BSF",
                expected = ExpectedTransaction(
                    amount = BigDecimal("55.00"),
                    currency = "SAR",
                    type = TransactionType.CREDIT,
                    merchant = "SAMPLE MERCHANT",
                    accountLast4 = "9999",
                    balance = BigDecimal("255.35"),
                    creditLimit = BigDecimal("15744.65"),
                    reportedAvailableCredit = ParsedAvailableCredit(BigDecimal("15744.65"), "SAR"),
                    isFromCard = true
                )
            ),
            ParserTestCase(
                name = "Incoming Transfer — English",
                message = "Incoming Transfer\n" +
                    "Amount: SAR 500.00\n" +
                    "To: ****0136\n" +
                    "From: SAMPLE SENDER\n" +
                    "IBAN: ****4318\n" +
                    "ARAB NATIONAL BANK\n" +
                    "At: 01-01-2027 10:00:00",
                sender = "BSF",
                expected = ExpectedTransaction(
                    amount = BigDecimal("500.00"),
                    currency = "SAR",
                    type = TransactionType.INCOME,
                    merchant = "SAMPLE SENDER",
                    accountLast4 = "0136",
                    reference = "****4318"
                )
            ),
            ParserTestCase(
                name = "Reverse Transaction — English",
                message = "Reverse Transaction By: *9999;\n" +
                    "Credit Card Amount: SAR 25.00 \n" +
                    "Transaction Fees 0.00 \n" +
                    "At: Sample Merchant \n" +
                    "Outstanding Balance: SAR 100.31 \n" +
                    "Available Balance SAR 15899.69 \n" +
                    "Date: 01-01-2027 14:00:00",
                sender = "BSF",
                expected = ExpectedTransaction(
                    amount = BigDecimal("25.00"),
                    currency = "SAR",
                    type = TransactionType.INCOME,
                    merchant = "Sample Merchant",
                    accountLast4 = "9999",
                    balance = BigDecimal("100.31"),
                    creditLimit = BigDecimal("15899.69"),
                    reportedAvailableCredit = ParsedAvailableCredit(BigDecimal("15899.69"), "SAR"),
                    isFromCard = true
                )
            ),
            ParserTestCase(
                name = "Transaction Refund — English",
                message = "Transaction Refund Amount: SAR 1.00 \n" +
                    "Exchange Rate 1.00 \n" +
                    "Transaction Fees 0.00 \n" +
                    "At: SAMPLE_CARD_REGISTR \n" +
                    "Card type: Visa Lifestyle Credit Card \n" +
                    "Card Number: 400000_9999 \n" +
                    "Outstanding Balance: SAR 99.93 \n" +
                    "Available Balance SAR 15900.07 \n" +
                    "Date: 01-01-2027 \n" +
                    "Time: 14:05:00",
                sender = "BSF",
                expected = ExpectedTransaction(
                    amount = BigDecimal("1.00"),
                    currency = "SAR",
                    type = TransactionType.INCOME,
                    merchant = "SAMPLE_CARD_REGISTR",
                    accountLast4 = "9999",
                    balance = BigDecimal("99.93"),
                    creditLimit = BigDecimal("15900.07"),
                    reportedAvailableCredit = ParsedAvailableCredit(BigDecimal("15900.07"), "SAR"),
                    isFromCard = true
                )
            ),
            ParserTestCase(
                name = "Credit Card Payment is a receipt, not a transaction",
                message = "Credit Card Payment\n" +
                    "SAR 1000.10\n" +
                    "Credit Card *9999\n" +
                    "Account Number *1234\n" +
                    "Balance 15000.87\n" +
                    "On 01-01-2027 16:00:00",
                sender = "BSF",
                shouldParse = false
            ),
            ParserTestCase(
                name = "SADAD Payment — English",
                message = "SADAD Payment\n" +
                    "From: *9999;Credit Card\n" +
                    "Amount: SAR 150.00\n" +
                    "Balance: SAR 14850.10\n" +
                    "Date: 01-01-2027 17:00:00",
                sender = "BSF",
                expected = ExpectedTransaction(
                    amount = BigDecimal("150.00"),
                    currency = "SAR",
                    type = TransactionType.CREDIT,
                    merchant = "SADAD Payment",
                    accountLast4 = "9999",
                    expectNullBalance = true,
                    isFromCard = true
                )
            ),
            ParserTestCase(
                name = "SADAD/MOI Payment — English",
                message = "SADAD/MOI Payment\nFrom: *9999;Credit Card\nAmount: SAR 150.00",
                sender = "BSF",
                expected = ExpectedTransaction(
                    amount = BigDecimal("150.00"),
                    currency = "SAR",
                    type = TransactionType.CREDIT,
                    merchant = "SADAD/MOI Payment",
                    accountLast4 = "9999",
                    isFromCard = true
                )
            ),
            ParserTestCase(
                name = "SADAD Payment from an account is an expense",
                message = "SADAD Payment\nFrom: *1234\nAmount: SAR 150.00",
                sender = "BSF",
                expected = ExpectedTransaction(
                    amount = BigDecimal("150.00"),
                    currency = "SAR",
                    type = TransactionType.EXPENSE,
                    merchant = "SADAD Payment",
                    accountLast4 = "1234",
                    isFromCard = false
                )
            ),
            ParserTestCase(
                name = "A shop with OTP inside its name is still a purchase",
                message = "Online Purchase\nSAR 55.00\nAt HOTPOT HOUSE\nCredit Card *9999",
                sender = "BSF",
                expected = ExpectedTransaction(
                    amount = BigDecimal("55.00"),
                    currency = "SAR",
                    type = TransactionType.CREDIT,
                    merchant = "HOTPOT HOUSE",
                    accountLast4 = "9999",
                    isFromCard = true
                )
            ),
            ParserTestCase(
                name = "One-time code is not a transaction",
                message = "Online Purchase\nOTP: 123456\nAmount: SAR 55.00\nAt: SAMPLE MERCHANT",
                sender = "BSF",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Declined purchase is not a transaction",
                message = "Online Purchase Declined\nAmount: SAR 55.00\nAt: SAMPLE MERCHANT\nCredit Card *9999",
                sender = "BSF",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Insufficient funds is not a transaction",
                message = "Online Purchase\nAmount: SAR 55.00\nAt: SAMPLE MERCHANT\nDeclined: insufficient funds",
                sender = "BSF",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Card statement is not a transaction",
                message = "Credit Card Statement Issued\nCredit Card *9999\nTotal Amount Due: SAR 200.63",
                sender = "BSF",
                shouldParse = false
            )
        )

        val handleChecks = listOf(
            "BSF" to true,
            "AD-BSF-S" to true,
            "STC" to false,
            "SAB" to false,
            "UNKNOWN" to false
        )

        return ParserTestUtils.runTestSuite(parser, cases, handleChecks, "BSF Bank Parser")
    }
}
