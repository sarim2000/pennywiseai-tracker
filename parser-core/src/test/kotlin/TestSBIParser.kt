import com.pennywiseai.parser.core.ParsedAvailableCredit
import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.bank.SBIBankParser
import com.pennywiseai.parser.core.test.ExpectedTransaction
import com.pennywiseai.parser.core.test.ParserTestCase
import com.pennywiseai.parser.core.test.ParserTestUtils
import com.pennywiseai.parser.core.test.SimpleTestCase
import org.junit.jupiter.api.*
import java.math.BigDecimal

class SBIBankParserTest {

    @TestFactory
    fun `sbi parser handles debit alerts`(): List<DynamicTest> {
        val parser = SBIBankParser()

        ParserTestUtils.printTestHeader(
            parserName = "SBI Bank",
            bankName = parser.getBankName(),
            currency = parser.getCurrency()
        )

        val testCases = listOf(
            ParserTestCase(
                name = "Debit mentioning customer care still parses",
                message = "Rs.500 debited from A/c X0000 on 13Sep25. Avl Bal Rs.1000. If not done by you, contact customer care.",
                sender = "VM-SBIINB-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("500"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    expectNullReportedAvailableCredit = true
                )
            ),
            ParserTestCase(
                name = "IMPS credit from a person - payer after the linked mobile number",
                message = "Dear Customer, Your a/c no. XXXXXXXX1234 is credited by Rs.2500.50 on 12-11-26 by a/c linked to mobile XXXXXXXXXX-SAMPLE USER (IMPS Ref no 510048508040).If not done by you, call 1800000000. -SBI",
                sender = "AD-SBINB-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("2500.50"),
                    currency = "INR",
                    type = TransactionType.INCOME,
                    merchant = "SAMPLE USER",
                    reference = "510048508040",
                    accountLast4 = "1234"
                )
            ),
            ParserTestCase(
                name = "IMPS credit from a person - dotted payer name stays whole",
                message = "Dear Customer, Your a/c no. XXXXXXXX1234 is credited by Rs.2500.50 on 12-11-26 by a/c linked to mobile XXXXXXXXXX-SAMPLE Q. USER (IMPS Ref no 510048508040).If not done by you, call 1800000000. -SBI",
                sender = "AD-SBINB-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("2500.50"),
                    currency = "INR",
                    type = TransactionType.INCOME,
                    merchant = "SAMPLE Q. USER",
                    reference = "510048508040",
                    accountLast4 = "1234"
                )
            ),
            ParserTestCase(
                // parse() normalizes dash variants to "-" before stripping
                // non-ASCII characters.
                name = "IMPS credit from a person - en dash separator",
                message = "Dear Customer, Your a/c no. XXXXXXXX1234 is credited by Rs.2500.50 on 12-11-26 by a/c linked to mobile XXXXXXXXXX\u2013SAMPLE USER (IMPS Ref no 510048508040).If not done by you, call 1800000000. -SBI",
                sender = "AD-SBINB-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("2500.50"),
                    currency = "INR",
                    type = TransactionType.INCOME,
                    merchant = "SAMPLE USER",
                    reference = "510048508040",
                    accountLast4 = "1234"
                )
            ),
            ParserTestCase(
                // The payer's own leading X must not be eaten by the mobile mask.
                name = "IMPS credit from a person - X-initial payer after an en dash",
                message = "Dear Customer, Your a/c no. XXXXXXXX1234 is credited by Rs.2500.50 on 12-11-26 by a/c linked to mobile XXXXXXXXXX\u2013XAMPLE USER (IMPS Ref no 510048508040).If not done by you, call 1800000000. -SBI",
                sender = "AD-SBINB-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("2500.50"),
                    currency = "INR",
                    type = TransactionType.INCOME,
                    merchant = "XAMPLE USER",
                    reference = "510048508040",
                    accountLast4 = "1234"
                )
            ),
            ParserTestCase(
                // Spaces around the separator must not end up in the payer name.
                name = "IMPS credit from a person - spaces around the separator",
                message = "Dear Customer, Your a/c no. XXXXXXXX1234 is credited by Rs.2500.50 on 12-11-26 by a/c linked to mobile XXXXXXXXXX - SAMPLE USER (IMPS Ref no 510048508040).If not done by you, call 1800000000. -SBI",
                sender = "AD-SBINB-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("2500.50"),
                    currency = "INR",
                    type = TransactionType.INCOME,
                    merchant = "SAMPLE USER",
                    reference = "510048508040",
                    accountLast4 = "1234"
                )
            ),
            ParserTestCase(
                name = "Staff retention alert - Should Not Parse",
                message = "Rs 40,62,970.00 has been credited in CA no. XXXXX000000 of SAMPLE TRADERS. Please Contact customer to explore possibility of retention of funds in CA-SBI",
                sender = "VM-CBSSBI-S",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Debit card transaction",
                message = "Dear Customer, transaction number 1234 for Rs.383.00 by SBI Debit Card 0000 done at merchant on 13Sep25 at 21:38:26. Your updated available balance is Rs.999999999. If not done by you, forward this SMS to 7400165218/ call 1800111109/9449112211 to block card. GOI helpline for cyber fraud 1930.",
                sender = "ATMSBI",
                expected = ExpectedTransaction(
                    amount = BigDecimal("383.00"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    accountLast4 = "0000"
                )
            ),
            ParserTestCase(
                name = "Standard debit message",
                message = "Rs.500 debited from A/c X1234 on 13Sep25. Avl Bal Rs.999999999",
                sender = "ATMSBI",
                expected = ExpectedTransaction(
                    amount = BigDecimal("500"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    accountLast4 = "1234"
                )
            )
        )

        val handleChecks = listOf(
            "ATMSBI" to true,
            "SBICRD" to true,
            "SBIBK" to true,
            "SBI CARDS AND PAYMENT SERVICES" to true,
            "UNKNOWN" to false
        )

        return ParserTestUtils.runTestSuite(
            parser = parser,
            testCases = testCases,
            handleCases = handleChecks,
            suiteName = "SBI Parser"
        )
    }

    @TestFactory
    fun `sbi card parser handles unicode math sans-serif SMS`(): List<DynamicTest> {
        val parser = SBIBankParser()

        val testCases = listOf(
            ParserTestCase(
                name = "SBI Card Unicode Math Sans-Serif spending SMS",
                message = "Rs.90.00 𝗌𝗉𝖾𝗇𝗍 𝗈𝗇 𝗒𝗈𝗎𝗋 𝖲𝖡𝖨 𝖢𝗋𝖾𝖽𝗂𝗍 𝖢𝖺𝗋𝖽 𝖾𝗇𝖽𝗂𝗇𝗀 5667 at SUPREMEGOURMET on 13/02/26. 𝖳𝗋𝗑𝗇. 𝗇𝗈𝗍 𝖽𝗈𝗇𝖾 𝖻𝗒 𝗒𝗈𝗎? 𝖱𝖾𝗉𝗈𝗋𝗍 𝖺𝗍 https://sbicard.com/Dispute",
                sender = "SBI CARDS AND PAYMENT SERVICES",
                expected = ExpectedTransaction(
                    amount = BigDecimal("90.00"),
                    currency = "INR",
                    type = TransactionType.CREDIT,
                    merchant = "SUPREMEGOURMET",
                    accountLast4 = "5667",
                    isFromCard = true,
                    expectNullReportedAvailableCredit = true
                )
            ),
            ParserTestCase(
                name = "SBI Card standard credit card spending",
                message = "Rs.259.00 spent on your SBI Credit Card ending with 1234 on 15Jan26. Your available limit is Rs.1,235.00. If not done by you, call 39 02 02 02.",
                sender = "SBICRD",
                expected = ExpectedTransaction(
                    amount = BigDecimal("259.00"),
                    currency = "INR",
                    type = TransactionType.CREDIT,
                    accountLast4 = "1234",
                    isFromCard = true,
                    creditLimit = BigDecimal("1235.00"),
                    reportedAvailableCredit = ParsedAvailableCredit(BigDecimal("1235.00"), "INR")
                )
            ),
            ParserTestCase(
                name = "SBI Card payment credited",
                message = "Your payment of Rs.1,644.55 has been credited to your SBI Credit Card ending with 5667. Your available limit is Rs.48,355.45.",
                sender = "SBICRD",
                expected = ExpectedTransaction(
                    amount = BigDecimal("1644.55"),
                    currency = "INR",
                    type = TransactionType.INCOME,
                    accountLast4 = "5667",
                    isFromCard = true,
                    creditLimit = BigDecimal("48355.45"),
                    expectNullReportedAvailableCredit = true
                )
            ),
            ParserTestCase(
                name = "SBI Card cashback received",
                message = "Dear Cardholder, Cashback of Rs.16.00 has been received on your SBI Credit Card XX1234 from Google Pay on 24-12-26.",
                sender = "VM-SBICRD-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("16.00"),
                    currency = "INR",
                    type = TransactionType.INCOME,
                    merchant = "Google Pay",
                    accountLast4 = "1234",
                    isFromCard = true,
                    expectNullReportedAvailableCredit = true
                )
            ),
            ParserTestCase(
                name = "SBI Card Bill Pay Alert reminder is not a transaction (#1255)",
                message = "SBI Card Bill Pay Alert! Dear Cardholder, you have a new Jio Postpaid Fetch and Pay bill with account no. XXXXXXXXXX for Rs. 1234.56 due by 20-Nov-2026. Click here to pay now: https://ila.sbicard.com/d/ebp - SBI Card",
                sender = "JD-SBICRD-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal.ZERO,
                    currency = "INR",
                    type = TransactionType.CREDIT
                ),
                shouldParse = false
            ),
            ParserTestCase(
                name = "Bill Pay Alert wording alone is not a transaction",
                message = "SBI Card Bill Pay Alert! Dear Cardholder, you have a new Jio Postpaid bill with account no. XXXXXXXXXX for Rs. 850.00 due by 22-Nov-2026. Click here to pay now. - SBI Card",
                sender = "JD-SBICRD-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal.ZERO,
                    currency = "INR",
                    type = TransactionType.CREDIT
                ),
                shouldParse = false
            ),
            ParserTestCase(
                name = "Fetch and Pay bill wording alone is not a transaction",
                message = "Dear Cardholder, you have a new Jio Postpaid Fetch and Pay bill for Rs. 640.00 due by 25-Nov-2026. - SBI Card",
                sender = "JD-SBICRD-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal.ZERO,
                    currency = "INR",
                    type = TransactionType.CREDIT
                ),
                shouldParse = false
            ),
            ParserTestCase(
                name = "Autopay debit against an e-mandate is a card spend",
                message = "Transaction Successful! Rs.1,499.00 has been debited to your SBI Credit Card XX1234 against recurring e-mandate registered by you at merchant site. Details: Merchant: EXAMPLESTREAMSUB SiHub ID: AbCdEF1GhI Trxn. Ref. No.: 123456789012345 Date: 05-Nov-2026. Time: 10:20:30 Manage E-mandate at www.sbicard.com/emandates or call us at 18000000000 for any grievances. TnC apply",
                sender = "JD-SBICRD-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("1499.00"),
                    currency = "INR",
                    type = TransactionType.CREDIT,
                    merchant = "EXAMPLESTREAMSUB",
                    accountLast4 = "1234",
                    reference = "123456789012345",
                    isFromCard = true
                )
            ),
            ParserTestCase(
                name = "E-mandate registration is not a transaction",
                message = "E-mandate registered successfully for EXAMPLESTREAMSUB on your SBI Credit Card ending 1234 for a maximum of Rs.15,000.00. SiHub ID: AbCdEF1GhI. - SBI Card",
                sender = "JD-SBICRD-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal.ZERO,
                    currency = "INR",
                    type = TransactionType.CREDIT
                ),
                shouldParse = false
            ),
            ParserTestCase(
                name = "Upcoming e-mandate debit is not a transaction",
                message = "Rs.1,499.00 will be debited to your SBI Credit Card XX1234 against recurring e-mandate for EXAMPLESTREAMSUB on 05-Nov-2026. - SBI Card",
                sender = "JD-SBICRD-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal.ZERO,
                    currency = "INR",
                    type = TransactionType.CREDIT
                ),
                shouldParse = false
            ),
            ParserTestCase(
                name = "Failed payment is not a transaction",
                message = "Txn of Rs 1234.05 for Axis Bank Credit ... with ref no AB12CD34 is FAILED. If debited it will be refunded within 3-4 working days-SBI",
                sender = "JD-SBIINB-S",
                shouldParse = false
            ),
            ParserTestCase(
                name = "SBI Card spend from JD-SBICRD-S still parses",
                message = "Rs.499.00 spent on your SBI Credit Card ending with 1234 at JIOPOSTPAID on 15/11/26. Trxn. not done by you? Report at https://sbicard.com/Dispute",
                sender = "JD-SBICRD-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("499.00"),
                    currency = "INR",
                    type = TransactionType.CREDIT,
                    merchant = "JIOPOSTPAID",
                    accountLast4 = "1234",
                    isFromCard = true
                )
            )
        )

        val handleCases = emptyList<Pair<String, Boolean>>()

        return ParserTestUtils.runTestSuite(
            parser = parser,
            testCases = testCases,
            handleCases = handleCases,
            suiteName = "SBI Card"
        )
    }

    @TestFactory
    fun `sbi reports only the verified explicit rupee availability`(): List<DynamicTest> {
        val purchase = "Rs.259.00 spent on your SBI Credit Card ending with 1234 on 15Jan26."
        fun expected(legacyLimit: String? = null, reported: String? = null) = ExpectedTransaction(
            amount = BigDecimal("259.00"), currency = "INR", type = TransactionType.CREDIT,
            accountLast4 = "1234", isFromCard = true, creditLimit = legacyLimit?.let(::BigDecimal),
            reportedAvailableCredit = reported?.let { ParsedAvailableCredit(BigDecimal(it), "INR") },
            expectNullReportedAvailableCredit = reported == null
        )
        val cases = listOf(
            ParserTestCase(
                name = "Zero available credit at the end of the notice",
                message = purchase + " Your available limit is Rs.0.00.",
                sender = "SBICRD", expected = expected("0.00", reported = "0.00")
            ),
            ParserTestCase(
                name = "Legacy generic total limit is not a bank-reported available figure",
                message = purchase + " Total credit limit Rs.45,000.00.",
                sender = "SBICRD", expected = expected("45000.00")
            ),
            ParserTestCase(
                name = "An available balance is not available credit",
                message = purchase + " Your available balance is Rs.1,235.00.",
                sender = "SBICRD", expected = expected()
            ),
            ParserTestCase(
                name = "Unverified foreign currency field is not inferred as INR",
                message = purchase + " Your available limit is USD 1,235.00.",
                sender = "SBICRD", expected = expected()
            ),
            ParserTestCase(
                name = "A conflicting currency symbol is not discarded from the typed field",
                message = purchase + " Your available limit is Rs.1,235.00 €.",
                sender = "SBICRD", expected = expected("1235.00")
            ),
            ParserTestCase(
                name = "Malformed amount grouping keeps only the legacy parser behavior",
                message = purchase + " Your available limit is Rs.12,34.56.",
                sender = "SBICRD", expected = expected("1234.56")
            ),
            ParserTestCase(
                name = "A third fractional digit must not become a truncated availability",
                message = purchase + " Your available limit is Rs.1,235.005.",
                sender = "SBICRD", expected = expected("1235.00")
            ),
            ParserTestCase(
                name = "Repeated availability fields cannot prove one bank-reported amount",
                message = purchase + " Your available limit is Rs.1,235.00. Your available limit is Rs.50.00.",
                sender = "SBICRD", expected = expected("1235.00")
            )
        )
        return ParserTestUtils.runTestSuite(SBIBankParser(), cases, suiteName = "SBI reported available credit")
    }

    @TestFactory
    fun `factory resolves sbi card senders`(): List<DynamicTest> {
        val cases = listOf(
            SimpleTestCase(
                bankName = "State Bank of India",
                sender = "SBI CARDS AND PAYMENT SERVICES",
                currency = "INR",
                message = "Rs.90.00 spent on your SBI Credit Card ending 5667 at SUPREMEGOURMET on 13/02/26.",
                expected = ExpectedTransaction(
                    amount = BigDecimal("90.00"),
                    currency = "INR",
                    type = TransactionType.CREDIT
                ),
                shouldHandle = true
            )
        )

        return ParserTestUtils.runFactoryTestSuite(cases, "SBI Card factory tests")
    }

    @TestFactory
    fun `sbi government benefit keeps its account`(): List<DynamicTest> = ParserTestUtils.runTestSuite(
        SBIBankParser(),
        listOf(
            ParserTestCase(
                name = "DBT credit",
                message = "Dear Customer, DBT/Govt. payment of Rs. 2,000.00 credited to your Acc No. XXXXX111111 on 14/08/30-SBI",
                sender = "AD-CBSSBI-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("2000.00"),
                    currency = "INR",
                    type = TransactionType.INCOME,
                    merchant = "Government payment",
                    accountLast4 = "1111"
                )
            )
        ),
        emptyList(),
        "SBI DBT"
    )
}
