import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.bank.HDFCBankParser
import com.pennywiseai.parser.core.test.ExpectedTransaction
import com.pennywiseai.parser.core.test.ParserTestCase
import com.pennywiseai.parser.core.test.ParserTestUtils
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.math.BigDecimal

/**
 * HDFC alert emails as the app hands them over: Gmail text collapsed to one line
 * (GmailMessage.text). Wording from public parser fixtures; names, VPAs, refs and
 * account digits are made up.
 */
class TestHDFCBankEmail {

    @TestFactory
    fun `HDFC alert emails`(): List<DynamicTest> = ParserTestUtils.runTestSuite(
        HDFCBankParser(),
        listOf(
            ParserTestCase(
                name = "UPI debit, current format",
                message = "Dear Customer, Greetings from HDFC Bank! Rs.70.00 is debited from your account ending 1234 towards VPA test.merchant@ybl (TEST MERCHANT) on 08-05-26. UPI transaction reference no.: 100000000001. If you did not authorize this transaction, please report it immediately at: a. When in India (Toll free): 1800 000 0000 b. When abroad: 0000 00000000 c. Or SMS 'BLOCK UPI' to 0000000000. We're here to support you in every step of the way. Warm regards, HDFC Bank",
                sender = "HDFC EMAIL",
                expected = ExpectedTransaction(
                    amount = BigDecimal("70.00"), currency = "INR", type = TransactionType.EXPENSE,
                    merchant = "TEST MERCHANT", reference = "100000000001", accountLast4 = "1234",
                ),
            ),
            ParserTestCase(
                name = "UPI debit to a masked Razorpay VPA",
                message = "Dear Customer, Greetings from HDFC Bank! Rs.42.00 is debited from your account ending 5678 towards VPA *********.rzp@hdfcbank (TEST CAFE) on 18-12-26. UPI transaction reference no.: 100000000009. If you did not authorize this transaction, please report it immediately at: a. When in India (Toll free): 1800 000 0000 b. When abroad: 0000 00000000 c. Or SMS 'BLOCK UPI' to 0000000000. We're here to support you in every step of the way. Warm regards, HDFC Bank",
                sender = "HDFC EMAIL",
                expected = ExpectedTransaction(
                    amount = BigDecimal("42.00"), currency = "INR", type = TransactionType.EXPENSE,
                    merchant = "TEST CAFE", reference = "100000000009", accountLast4 = "5678",
                ),
            ),
            ParserTestCase(
                name = "UPI debit, older format",
                message = "Dear Customer, Rs.300.00 has been debited from account 1234 to VPA test.shop@pty Test Shop on 05-05-26. Your UPI transaction reference number is 100000000002. If you did not authorize this transaction, please report it immediately by calling 18000000000 Or SMS BLOCK UPI to 0000000000. Warm Regards, HDFC Bank",
                sender = "HDFC EMAIL",
                expected = ExpectedTransaction(
                    amount = BigDecimal("300.00"), currency = "INR", type = TransactionType.EXPENSE,
                    reference = "100000000002", accountLast4 = "1234",
                ),
            ),
            ParserTestCase(
                name = "UPI credit",
                message = "Dear Customer, Greetings from HDFC Bank! We're writing to inform you that Rs.2,775.00 has been successfully credited to your HDFC Bank account ending in 1234. Transaction Details: a. Date: 02-10-26 b. Sender: TEST PAYER (VPA: test.payer@axisbank) c. UPI Reference No.: 100000000003 Need Help?",
                sender = "HDFC EMAIL",
                expected = ExpectedTransaction(
                    amount = BigDecimal("2775.00"), currency = "INR", type = TransactionType.INCOME,
                    reference = "100000000003", accountLast4 = "1234",
                ),
            ),
            ParserTestCase(
                name = "Balance notice is not a transaction",
                message = "Dear Customer, Greetings from HDFC Bank! Available balance in your account ending XX1234 is Rs. INR 21401.52 as on 24-NOV-26. The balance in the account does not include the uncleared cheque amount.",
                sender = "HDFC EMAIL",
                shouldParse = false,
            ),
        ),
    )
}
