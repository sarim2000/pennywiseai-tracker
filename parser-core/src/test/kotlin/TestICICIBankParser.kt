import com.pennywiseai.parser.core.ParsedAvailableCredit
import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.bank.ICICIBankParser
import com.pennywiseai.parser.core.test.ExpectedTransaction
import com.pennywiseai.parser.core.test.ParserTestCase
import com.pennywiseai.parser.core.test.ParserTestUtils
import org.junit.jupiter.api.*
import java.math.BigDecimal

class ICICIBankParserTest {

    @TestFactory
    fun `ICICI ignores incomplete or ambiguous available credit while keeping the purchase`(): List<DynamicTest> {
        val card = "USD 20.00 spent using ICICI Bank Card XX1234 on 01-Jan-30 on TEST SHOP."
        val expected = ExpectedTransaction(
            amount = BigDecimal("20.00"), currency = "USD", type = TransactionType.CREDIT,
            accountLast4 = "1234", expectNullReportedAvailableCredit = true
        )
        val fields = listOf(
            "bare limit" to "Credit Limit: INR 1500.00.",
            "explicit deposit balance label" to "Available Balance: INR 1500.00.",
            "wrong currency" to "Avl Limit: USD 1500.00.",
            "ambiguous currencies" to "Avl Limit: INR 1500.00 USD.",
            "truncated decimal would change the amount" to "Avl Limit: INR 1500.001.",
            "repeated availability label" to "Avl Limit: INR 1500.00. Available Limit: INR 2500.00."
        )
        return ParserTestUtils.runTestSuite(ICICIBankParser(), fields.map { (name, field) ->
            ParserTestCase(name, "$card $field", "JM-ICICIT-S", expected)
        })
    }

    @TestFactory
    fun `icici parser handles currency and autopay flows`(): List<DynamicTest> {
        val parser = ICICIBankParser()

        ParserTestUtils.printTestHeader(
            parserName = "ICICI Bank",
            bankName = parser.getBankName(),
            currency = parser.getCurrency()
        )

        val testCases = listOf(
            ParserTestCase(
                name = "USD card purchase",
                message = "USD 11.80 spent using ICICI Bank Card XX7004 on 03-Sep-25 on 1xJetBrains AI . Avl Limit: INR 17,95,899.53. If not you, call 1800 2662/SMS BLOCK 7004 to 9215676766.",
                sender = "JM-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("11.80"),
                    currency = "USD",
                    type = TransactionType.CREDIT,
                    merchant = "1xJetBrains AI",
                    accountLast4 = "7004",
                    reportedAvailableCredit = ParsedAvailableCredit(BigDecimal("1795899.53"), "INR")
                )
            ),
            ParserTestCase(
                name = "EUR card purchase",
                message = "EUR 50.00 spent using ICICI Bank Card XX1234 on 05-Sep-25 on Amazon DE. Avl Limit: INR 2,00,000.00. SMS BLOCK 1234 to 9215676766",
                sender = "JM-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("50.00"),
                    currency = "EUR",
                    type = TransactionType.CREDIT,
                    merchant = "Amazon DE",
                    accountLast4 = "1234",
                    reportedAvailableCredit = ParsedAvailableCredit(BigDecimal("200000.00"), "INR")
                )
            ),
            ParserTestCase(
                name = "INR card purchase",
                message = "INR 500.00 spent using ICICI Bank Card XX5678 on 06-Sep-25 on Swiggy. Avl Limit: INR 1,50,000.00.",
                sender = "JM-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("500.00"),
                    currency = "INR",
                    type = TransactionType.CREDIT,
                    merchant = "Swiggy",
                    accountLast4 = "5678",
                    reportedAvailableCredit = ParsedAvailableCredit(BigDecimal("150000.00"), "INR")
                )
            ),
            ParserTestCase(
                name = "UPI app payment, December 2026 wording",
                message = "ICICI Bank Savings Account XX123 is debited for Rs 60.00 on 01-Jan-30 at 12:07:21 for payment to TEST TIFFIN C from UPI App. UPI Ref. No.: 100000000001. Call 18002662 for dispute.",
                sender = "AX-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("60.00"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    merchant = "TEST TIFFIN C",
                    accountLast4 = "123",
                    reference = "100000000001"
                )
            ),
            ParserTestCase(
                name = "UPI app payment received, December 2026 wording",
                message = "ICICI Bank Savings Account XX123 is credited with Rs 6.00 on 01-Jan-30 at 08:59:27 for payment received from TEST INDIA DI via UPI App. UPI Ref. No.: 100000000002.",
                sender = "AX-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("6.00"),
                    currency = "INR",
                    type = TransactionType.INCOME,
                    merchant = "TEST INDIA DI",
                    accountLast4 = "123",
                    reference = "100000000002"
                )
            ),
            ParserTestCase(
                name = "AutoPay mandate set up, no money moved",
                message = "Your AutoPay mandate with ASPRESENTED is successfully created towards MUTUAL FUNDS NC from 01-Jan-30 to 01-Jan-60 for Rs 15000.00, RRN 100000000003-ICICI Bank.",
                sender = "AX-ICICIT-S",
                shouldParse = false
            ),
            ParserTestCase(
                name = "iWish flexible recurring deposit",
                message = "ICICI Bank Acc XX123 debited Rs. 39.00 on 01-Jan-30 InfoINF*IWISH ABC.Avl Bal Rs. 1,00,000.29.To dispute call 18002662 or SMS BLOCK 123 to 9215676766",
                sender = "TX-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("39.00"),
                    currency = "INR",
                    type = TransactionType.INVESTMENT,
                    merchant = "ICICI Bank iWish",
                    accountLast4 = "123",
                    balance = BigDecimal("100000.29")
                )
            ),
            ParserTestCase(
                name = "Future autopay notification",
                message = "Your account will be debited with Rs 649.00 on 03-Oct-25 towards Netflix Entertainment Ser for AutoPay MERCHANTMANDATE, RRN 421723106963-ICICI Bank.",
                sender = "AX-ICICIT-S",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Actual autopay debit",
                message = "Your account has been debited with Rs 649.00 towards Netflix Entertainment Ser for AutoPay MERCHANTMANDATE. RRN 421723106963. Avl Bal Rs 10,000.00-ICICI Bank",
                sender = "AX-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("649.00"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    merchant = "Netflix Entertainment Ser",
                    balance = BigDecimal("10000.00"),
                    reference = "421723106963"
                )
            ),
            ParserTestCase(
                name = "Auto debit skipped because the bill was already paid",
                message = "Auto debit of SAMPLEFIBER bill of Rs 1234.50 for 100000000001 not processed as bill already paid via ICICI Bank on 01-Jan-30",
                sender = "BP-ICICIT-S",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Actual debit that also mentions a skipped duplicate",
                message = "Your account has been debited with Rs 649.00 towards Netflix Entertainment Ser for AutoPay MERCHANTMANDATE. RRN 421723106963. Duplicate request not processed as bill already paid.",
                sender = "AX-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("649.00"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    merchant = "Netflix Entertainment Ser",
                    reference = "421723106963"
                )
            ),
            ParserTestCase(
                name = "Personal loan advert",
                message = "Get a Personal Loan up to Rs 10 lakh credited to your Savings Account through your ICICI Bank Credit Card. Give a missed call to 08000000000. T&Cs apply.",
                sender = "JM-ICICIS-P",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Actual debit with a loan advert appended",
                message = "Your account has been debited with Rs 649.00 towards Netflix Entertainment Ser for AutoPay MERCHANTMANDATE. RRN 421723106963. Get a Personal Loan up to Rs 10 lakh.",
                sender = "AX-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("649.00"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    merchant = "Netflix Entertainment Ser",
                    reference = "421723106963"
                )
            ),
            ParserTestCase(
                name = "Future debit variation 1",
                message = "Rs. 500.00 will be debited from your account on 05-Oct-25 for EMI payment",
                sender = "AX-ICICIT-S",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Future debit variation 2",
                message = "Your ICICI Bank Account will be debited with Rs 1,000.00 on 10-Oct-25",
                sender = "AX-ICICIT-S",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Future debit variation 3",
                message = "AutoPay: Rs 299.00 will be debited on 15-Oct-25 for Spotify subscription",
                sender = "AX-ICICIT-S",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Failed Autopay, account not debited (#2028)",
                message = "Your account is not debited with Rs 845.32 towards HDFC Ergo Gener for Autopay due to cbs rejection 0116, RRN 700123456789-ICICI Bank.",
                sender = "AX-ICICIT-S",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Failed Autopay, account has not been debited",
                message = "Your account has not been debited with Rs 845.32 towards SAMPLE MERCHANT for Autopay, RRN 700123456789-ICICI Bank.",
                sender = "AX-ICICIT-S",
                shouldParse = false
            ),
            ParserTestCase(
                name = "A real debit with a fraud notice still parses",
                message = "ICICI Bank Acct XX123 debited for Rs 845.32 on 01-Jan-27. If your account was not debited by you, call 18002662.",
                sender = "AX-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("845.32"),
                    currency = "INR",
                    type = TransactionType.EXPENSE
                )
            ),
            ParserTestCase(
                name = "A duplicate that failed doesn't drop the real debit",
                message = "Your account has been successfully debited with Rs 845.32 for Autopay. Duplicate request was not debited.",
                sender = "AX-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("845.32"),
                    currency = "INR",
                    type = TransactionType.EXPENSE
                )
            ),
            ParserTestCase(
                name = "Failed Autopay, not debited by an amount",
                message = "Your account is not debited by Rs 845.32 for Autopay due to cbs rejection 0116-ICICI Bank.",
                sender = "AX-ICICIT-S",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Failed Autopay that promises a refund",
                message = "Your account is not debited with Rs 845.32 for Autopay. If charged, a refund will be processed-ICICI Bank.",
                sender = "AX-ICICIT-S",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Failed Autopay with a numbered Acc",
                message = "ICICI Bank Acc XX123 is not debited with Rs 845.32 for Autopay.",
                sender = "AX-ICICIT-S",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Failed Autopay with A/c No.",
                message = "Your A/c No. XX123 is not debited with Rs 845.32 for Autopay.",
                sender = "AX-ICICIT-S",
                shouldParse = false
            ),
            ParserTestCase(
                name = "A real debit with an if-not-debited notice",
                message = "ICICI Bank Acct XX123 debited for Rs 845.32 on 01-Jan-27. If your account is not debited within 24 hours, call 18002662.",
                sender = "AX-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("845.32"),
                    currency = "INR",
                    type = TransactionType.EXPENSE
                )
            ),
            ParserTestCase(
                name = "A completed refund still parses",
                message = "Your Acct XX123 is credited with Rs 845.32 on 01-Jan-27. Your account was not charged again and was not debited for the retry.",
                sender = "AX-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("845.32"),
                    currency = "INR",
                    type = TransactionType.INCOME
                )
            ),
            ParserTestCase(
                name = "Prepaid card OTP is not a transaction",
                message = "123456 is One-Time Password for INR 478.00 transaction towards SAMPLE MERCHANT using ICICI Bank INR Prepaid Card XX1234. OTPs are SECRET. DO NOT disclose",
                sender = "AX-ICICIT-S",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Credit card bill payment",
                message = "Payment of Rs 26,266.00 has been received on your ICICI Bank Credit Card XX9006 through Bharat Bill Payment System on 06-DEC-25.",
                sender = "AD-ICICIT-S",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Regular debit with UPI reference",
                message = "ICICI Bank Acct XX123 debited for Rs 500.00 on 01-Oct-25; merchant credited. UPI: 543210987654. Call 18002662 for dispute. Updated Bal: Rs 5,000.00",
                sender = "AX-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("500.00"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    accountLast4 = "123",
                    reference = "543210987654",
                    balance = BigDecimal("5000.00")
                )
            ),
            ParserTestCase(
                name = "Regular debit bill payment",
                message = "Rs. 1,000.00 has been debited from your account XX456 for bill payment. Avl Bal: Rs 3,000.00",
                sender = "AX-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("1000.00"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    balance = BigDecimal("3000.00")
                )
            ),
            ParserTestCase(
                name = "Regular debit with reference",
                message = "Your account has been successfully debited with Rs 250.00. Reference: TXN123456789",
                sender = "AX-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("250.00"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    reference = "TXN123456789"
                )
            ),
            ParserTestCase(
                name = "Salary credit with INF format",
                message = "ICICI Bank Account XX566 credited:Rs. 18,832.00 on 28-Feb-25. Info INF*000169831922*IQBO SAL FE. Available Balance is Rs. 28,076.14.",
                sender = "VM-ICICIT",
                expected = ExpectedTransaction(
                    amount = BigDecimal("18832.00"),
                    currency = "INR",
                    type = TransactionType.INCOME,
                    merchant = "Salary",
                    accountLast4 = "566",
                    balance = BigDecimal("28076.14")
                )
            ),
            ParserTestCase(
                name = "NFS Cash Withdrawal (ATM)",
                message = "ICICI Bank Acc XX921 debited Rs. 10,000.00 on 20-Jan-26 NFSCASH WDL. Avb Bal Rs. 3,943.84. To dispute Call 18002662 or SMS BLOCK 921 to 9215676766 .",
                sender = "JD-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("10000.00"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    merchant = "Cash Withdrawal",
                    accountLast4 = "921",
                    balance = BigDecimal("3943.84")
                )
            ),
            ParserTestCase(
                name = "NFS Cash Withdrawal with asterisks",
                message = "ICICI Bank Acc XX771 debited Rs. 10,000.00 on 20-Jan-26 NFS*CASH WDL*. Avb Bal Rs. 3,943.84. To dispute Call 18002662 or SMS BLOCK 771 to 9215676766 .",
                sender = "JD-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("10000.00"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    merchant = "Cash Withdrawal",
                    accountLast4 = "771",
                    balance = BigDecimal("3943.84")
                )
            ),
            ParserTestCase(
                // Delivery report for an outgoing NEFT; the debit SMS already booked it.
                name = "NEFT credited to beneficiary - Should Not Parse",
                message = "ICICI BANK NEFT Transaction with reference number IN00000000000000 for Rs. 22050.00 has been credited to the beneficiary account on 01-02-2026 at 10:32:51",
                sender = "JD-ICICIT-S",
                shouldParse = false
            ),
            ParserTestCase(
                name = "IMPS dual-account debit is TRANSFER",
                message = "ICICI Bank Acct XX123 debited with Rs 10 on 20-Dec-25 & Acct XX456 credited.IMPS:ABCDEF123456. Call 18002662 for dispute or SMS BLOCK 700 to 9215676766",
                sender = "JD-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("10"),
                    currency = "INR",
                    type = TransactionType.TRANSFER,
                    merchant = "IMPS Transfer",
                    accountLast4 = "123",
                    fromAccount = "123",
                    toAccount = "456",
                    reference = "ABCDEF123456"
                )
            ),
            ParserTestCase(
                name = "NEFT dual-account debit gets NEFT Transfer label",
                message = "ICICI Bank Acct XX111 debited with Rs 5000 on 15-Jan-26 & Acct XX222 credited. NEFT RRN ZX9876543210. -ICICI Bank",
                sender = "JD-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("5000"),
                    currency = "INR",
                    type = TransactionType.TRANSFER,
                    merchant = "NEFT Transfer",
                    accountLast4 = "111",
                    fromAccount = "111",
                    toAccount = "222",
                    reference = "ZX9876543210"
                )
            ),
            ParserTestCase(
                name = "IMPS dual-account with 'is debited' / 'is credited' variant",
                message = "ICICI Bank Acct XX333 is debited with Rs 200 and Acct XX444 is credited. IMPS:LMNOPQ987654. -ICICI Bank",
                sender = "JD-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("200"),
                    currency = "INR",
                    type = TransactionType.TRANSFER,
                    merchant = "IMPS Transfer",
                    accountLast4 = "333",
                    fromAccount = "333",
                    toAccount = "444",
                    reference = "LMNOPQ987654"
                )
            ),
            ParserTestCase(
                name = "ACH credit via ICICI",
                message = "ICICI Bank Account XX227 credited:Rs. 104.00 on 19-May-26. Info ACH*VARUNBEVERAGES LIMI*778. Available Balance is Rs 1,11,231.93",
                sender = "AD-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("104.00"),
                    currency = "INR",
                    type = TransactionType.INCOME,
                    merchant = "VARUNBEVERAGES LIMI Dividend",
                    accountLast4 = "227",
                    balance = BigDecimal("111231.93")
                )
            ),
            ParserTestCase(
                name = "Prepaid card debit takes the merchant from \"Info-\"",
                message = "Dear Customer, Rs 250.00 debited from ICICI Bank Prepaid Card 1234 on 17-Nov-26. Info- SAMPLE CAFE. The Available Balance is Rs 1,000.00 . Call 0000000000 for dispute or SMS BLOCK 1234 to 0000000000.",
                sender = "JD-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("250.00"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    merchant = "SAMPLE CAFE"
                )
            ),
            ParserTestCase(
                name = "ACH loan EMI to a housing finance lender is an EXPENSE, not INVESTMENT",
                message = "ICICI Bank Acc XX710 debited Rs. 26,916.00 on 10-Nov-26 InfoACH*LICHousin.Avl Bal Rs. 5,35,311.86.To dispute call 0000000000 or SMS BLOCK 710 to 0000000000",
                sender = "BP-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("26916.00"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    accountLast4 = "710",
                    balance = BigDecimal("535311.86")
                )
            ),
            ParserTestCase(
                name = "ACH EMI to BAJAJ FINSERV is an EXPENSE (\"finserv\" isn't NSE)",
                message = "ICICI Bank Acc XX710 debited Rs. 4,500.00 on 10-Nov-26 InfoACH*BAJAJ FINSERV EMI.Avl Bal Rs. 50,000.00.To dispute call 0000000000",
                sender = "BP-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("4500.00"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    accountLast4 = "710",
                    balance = BigDecimal("50000.00")
                )
            ),
            ParserTestCase(
                name = "NACH loan EMI to Edelweiss is an EXPENSE, not INVESTMENT",
                message = "ICICI Bank Acc XX710 debited Rs. 5,000.00 on 10-Nov-26 InfoNACH*EDELWEISS FINANCE LOAN EMI.Avl Bal Rs. 45,000.00.To dispute call 0000000000",
                sender = "BP-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("5000.00"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    accountLast4 = "710",
                    balance = BigDecimal("45000.00")
                )
            ),
            ParserTestCase(
                name = "NACH SIP to Edelweiss Financial Services stays INVESTMENT",
                message = "ICICI Bank Acc XX710 debited Rs. 2,000.00 on 10-Nov-26 InfoNACH*EDELWEISS FINANCIAL SERVICES.Avl Bal Rs. 43,000.00.To dispute call 0000000000",
                sender = "BP-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("2000.00"),
                    currency = "INR",
                    type = TransactionType.INVESTMENT,
                    accountLast4 = "710",
                    balance = BigDecimal("43000.00")
                )
            ),
            ParserTestCase(
                name = "ACH debit via ICICI is INVESTMENT",
                message = "ICICI Bank Account XX123 debited Rs. 5,000.00 on 19-May-26 InfoACH*BD-ACHKFL.Avl Bal Rs. 3,25,000.04.To dispute call 1800 blah blah",
                sender = "AX-ICICIT",
                expected = ExpectedTransaction(
                    amount = BigDecimal("5000.00"),
                    currency = "INR",
                    type = TransactionType.INVESTMENT,
                    // merchant = "", - can't detect merchant
                    accountLast4 = "123",
                    balance = BigDecimal("325000.04")
                )
            ),
            ParserTestCase(
                name = "ATM cash withdrawal (CAM* marker)",
                message = "ICICI Bank Acc XX611 debited Rs. 6,500.00 on 19-Jun-26 CAM*62712SRY*. Avb Bal Rs. 10,079.44. To dispute Call 18002662 or SMS BLOCK 611 to 9215676766",
                sender = "VM-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("6500.00"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    merchant = "ATM Withdrawal",
                    accountLast4 = "611",
                    balance = BigDecimal("10079.44")
                )
            ),
            ParserTestCase(
                name = "NEFT credit extracts payer name as merchant",
                message = "ICICI Bank Account XX378 credited:Rs. 6,000.00 on 24-Jun-26. Info NEFT-FDRLM4175907234-JOHN JOSE. Available Balance is Rs. 16,079.44.",
                sender = "VK-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("6000.00"),
                    currency = "INR",
                    type = TransactionType.INCOME,
                    merchant = "JOHN JOSE",
                    accountLast4 = "378",
                    balance = BigDecimal("16079.44")
                )
            ),
            ParserTestCase(
                name = "Bill-pay biller (InfoBIL* marker)",
                message = "ICICI Bank Acc XX342 debited Rs. 8,927.00 on 07-Jun-26 InfoBIL*Auto Loan.Avl Bal Rs. 1,248.78.To dispute call 18002662 or SMS BLOCK 342 to 9215676766",
                sender = "JD-ICICIT-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("8927.00"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    merchant = "Auto Loan",
                    accountLast4 = "342",
                    balance = BigDecimal("1248.78")
                )
            )
        )

        val handleChecks = listOf(
            "AX-ICICIT-S" to true,
            "JM-ICICIT-S" to true,
            "VM-ICICIT-S" to true,
            "ICICIB" to true,
            "ICICIBANK" to true,
            "HDFC" to false
        )

        return ParserTestUtils.runTestSuite(
            parser = parser,
            testCases = testCases,
            handleCases = handleChecks,
            suiteName = "ICICI Bank Parser"
        )
    }

    @TestFactory
    fun `icici parser handles UPI debit transactions with merchant credited pattern`(): List<DynamicTest> {
        val parser = ICICIBankParser()

        ParserTestUtils.printTestHeader(
            parserName = "ICICI Bank - UPI Debit Transactions",
            bankName = parser.getBankName(),
            currency = parser.getCurrency()
        )

        val testCases = listOf(
            ParserTestCase(
                name = "UPI Debit - DINDUGAL ORIGIN (Nov 10)",
                message = "ICICI Bank Acct XX051 debited for Rs 180.00 on 10-Nov-25; DINDUGAL ORIGIN credited. UPI:568069174081. Call 18002662 for dispute. SMS BLOCK 051 to 9215676766. 06:33 PM",
                sender = "ICICIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("180.00"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    merchant = "DINDUGAL ORIGIN",
                    reference = "568069174081",
                    accountLast4 = "051"
                )
            ),

            ParserTestCase(
                name = "UPI Debit - HOTEL SARADHAS (Nov 11)",
                message = "ICICI Bank Acct XX051 debited for Rs 210.00 on 11-Nov-25; HOTEL SARADHAS credited. UPI:531517664120. Call 18002662 for dispute. SMS BLOCK 051 to 9215676766. 06:57 PM",
                sender = "ICICIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("210.00"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    merchant = "HOTEL SARADHAS",
                    reference = "531517664120",
                    accountLast4 = "051"
                )
            ),

            ParserTestCase(
                name = "UPI Debit - DINDUGAL ORIGIN (Nov 12)",
                message = "ICICI Bank Acct XX051 debited for Rs 240.00 on 12-Nov-25; DINDUGAL ORIGIN credited. UPI:568205532451. Call 18002662 for dispute. SMS BLOCK 051 to 9215676766. 06:29 PM",
                sender = "ICICIB",
                expected = ExpectedTransaction(
                    amount = BigDecimal("240.00"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    merchant = "DINDUGAL ORIGIN",
                    reference = "568205532451",
                    accountLast4 = "051"
                )
            )
        )

        return ParserTestUtils.runTestSuite(
            parser = parser,
            testCases = testCases,
            suiteName = "ICICI Bank UPI Debit Transactions"
        )
    }
}
