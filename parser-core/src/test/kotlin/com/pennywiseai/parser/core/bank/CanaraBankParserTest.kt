package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.test.ExpectedTransaction
import com.pennywiseai.parser.core.test.ParserTestCase
import com.pennywiseai.parser.core.test.ParserTestUtils
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.math.BigDecimal

class CanaraBankParserTest {

    private val parser = CanaraBankParser()

    @TestFactory
    fun `canara bank parser handles key paths`(): List<DynamicTest> {
        val cases = listOf(
            ParserTestCase(
                name = "RTGS MF redemption credit typed as INCOME",
                message = "An amount of INR 13,30,614.75 has been credited to XXXX6785 on 02/12/2025 towards RTGS by Sender AXIS MUTUAL FUND REDEMPTION PO, IFSC UTIB0000004, Sender A/c XXXX9108, AXIS BANK, MUMBAI BRANCH, UTR UTIBR72025120200011461, Total Avail. Bal INR 2679815.88- Canara Bank",
                sender = "VA-CANBNK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("1330614.75"),
                    currency = "INR",
                    type = TransactionType.INCOME,
                    merchant = "AXIS MUTUAL FUND REDEMPTION PO",
                    accountLast4 = "9108"
                )
            ),
            ParserTestCase(
                name = "Compact Dr INR UPI debit from VK sender",
                message = "Dear Customer, Acct XXX123 Dr. INR 260.00 on 06/07/26 to SAMPLE MART; UPI: 123456789012; Bal INR 12,345.67.Not you? SMS BLOCKUPI to XXXXXXXXXX-CanaraBank",
                sender = "VK-CANBNK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("260.00"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    merchant = "SAMPLE MART",
                    reference = "123456789012",
                    accountLast4 = "123",
                    balance = BigDecimal("12345.67")
                )
            ),
            ParserTestCase(
                name = "Compact Dr Rs UPI debit from JK sender",
                message = "Dear Customer, Acct XXX456 Dr. Rs. 75.50 on 07/07/26 to CITY CAFE; UPI: 987654321098; Bal INR 9,876.54.Not you? SMS BLOCKUPI to XXXXXXXXXX-CanaraBank",
                sender = "JK-CANBNK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("75.50"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    merchant = "CITY CAFE",
                    reference = "987654321098",
                    accountLast4 = "456",
                    balance = BigDecimal("9876.54")
                )
            ),
            ParserTestCase(
                name = "Compact Dr rupee-symbol UPI debit",
                message = "Dear Customer, Acct XXX789 Dr. ₹41.00 on 08/07/26 to METRO TRANSIT; UPI: 456789012345; Bal INR 8,765.43.Not you? SMS BLOCKUPI to XXXXXXXXXX-CanaraBank",
                sender = "VK-CANBNK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("41.00"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    merchant = "METRO TRANSIT",
                    reference = "456789012345",
                    accountLast4 = "789",
                    balance = BigDecimal("8765.43")
                )
            ),
            ParserTestCase(
                name = "Compact Dr INR UPI debit with comma-terminated merchant",
                message = "Dear Customer, Acct XXX321 Dr. INR 88.00 on 09/07/26 to CORNER STORE, UPI: 111222333444; Bal INR 5,000.00.Not you? SMS BLOCKUPI to XXXXXXXXXX-CanaraBank",
                sender = "VK-CANBNK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("88.00"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    merchant = "CORNER STORE",
                    reference = "111222333444",
                    accountLast4 = "321",
                    balance = BigDecimal("5000.00")
                )
            ),
            ParserTestCase(
                name = "OTP quoting a Dr. INR amount is ignored (base guard not bypassed)",
                message = "123456 is your OTP for a Dr. INR 500.00 transaction on your Canara Bank card. Do not share it with anyone.-Canara Bank",
                sender = "VK-CANBNK-S",
                shouldParse = false
            ),
            ParserTestCase(
                name = "ATM free-transaction usage notification is ignored",
                message = "Card ending 4321: Dear Customer, you have done 02 out of 06 free transactions at Canara ATMs in this month. Charges applicable beyond free transactions.-Canara Bank",
                sender = "JK-CANBNK-S",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Credit card bill payment received is not income",
                message = "Payment of INR 1500.0 received for CanaraBank CreditCard 4321 on 05-11-2026. Avl limit: INR 50000.0",
                sender = "AX-CANBNK-S",
                shouldParse = false
            ),
            ParserTestCase(
                name = "UPI credit names the payer without the trailing ';' (#911)",
                message = upiCredit,
                sender = "JM-CANBNK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("1000.00"),
                    currency = "INR",
                    type = TransactionType.INCOME,
                    merchant = "TEST PAYEE",
                    accountLast4 = "123",
                    balance = BigDecimal("5000.00")
                )
            ),
            ParserTestCase(
                name = "UPI debit to a VPA shows its handle (#911)",
                message = upiDebitVpa,
                sender = "JM-CANBNK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("250.50"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    merchant = "testshop",
                    accountLast4 = "123",
                    balance = BigDecimal("3749.50")
                )
            ),
            ParserTestCase(
                name = "UPI debit payee with initials keeps the whole name",
                message = upiDebitInitials,
                sender = "JM-CANBNK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("80.00"),
                    currency = "INR",
                    type = TransactionType.EXPENSE,
                    merchant = "M. K. STORES",
                    balance = BigDecimal("3669.50")
                )
            ),
            ParserTestCase(
                name = "Compact IMPS credit ('Cr INR ... from X; IMPS:')",
                message = "A/c XX123 Cr INR 1,00,000.00 on 30/11/26 from TEST PAYER; IMPS: 123456789012; Bal INR 1,05,000.00-CanaraBank",
                sender = "JD-CANBNK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("100000.00"),
                    currency = "INR",
                    type = TransactionType.INCOME,
                    merchant = "TEST PAYER",
                    reference = "123456789012",
                    accountLast4 = "123",
                    balance = BigDecimal("105000.00")
                )
            ),
            ParserTestCase(
                name = "Compact NEFT credit",
                message = "A/c XX123 Cr INR 2,500.00 on 30/11/26 from TEST EMPLOYER; NEFT: N334260123456789; Bal INR 7,500.00-CanaraBank",
                sender = "JD-CANBNK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("2500.00"),
                    currency = "INR",
                    type = TransactionType.INCOME,
                    merchant = "TEST EMPLOYER",
                    reference = "N334260123456789",
                    accountLast4 = "123",
                    balance = BigDecimal("7500.00")
                )
            ),
            ParserTestCase(
                name = "Compact RTGS credit",
                message = "A/c XX123 Cr INR 5,00,000.00 on 30/11/26 from TEST TRADERS; RTGS: CNRBR52026113000123; Bal INR 5,07,500.00-CanaraBank",
                sender = "JD-CANBNK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("500000.00"),
                    currency = "INR",
                    type = TransactionType.INCOME,
                    merchant = "TEST TRADERS",
                    reference = "CNRBR52026113000123",
                    accountLast4 = "123",
                    balance = BigDecimal("507500.00")
                )
            ),
            ParserTestCase(
                name = "Compact credit with a one-digit decimal keeps the decimal",
                message = "A/c XX123 Cr INR 100.5 on 30/11/26 from TEST PAYER; IMPS: 123456789012; Bal INR 1,05,100.50-CanaraBank",
                sender = "JD-CANBNK-S",
                expected = ExpectedTransaction(
                    amount = BigDecimal("100.5"),
                    currency = "INR",
                    type = TransactionType.INCOME,
                    merchant = "TEST PAYER",
                    reference = "123456789012"
                )
            ),
            ParserTestCase(
                name = "Reminder quoting a compact Cr INR amount is ignored",
                message = "Reminder: scheduled IMPS Cr INR 500.00 to A/c XX123 is due on 30/11/26-Canara Bank",
                sender = "JD-CANBNK-S",
                shouldParse = false
            ),
            ParserTestCase(
                name = "Promo quoting a compact Cr INR amount is ignored",
                message = "Get Cr INR 500.00 cashback on your first UPI payment. Offer valid till 31/12/26. T&C apply.-Canara Bank",
                sender = "JD-CANBNK-S",
                shouldParse = false
            )
        )

        return ParserTestUtils.runTestSuite(
            parser = parser,
            testCases = cases,
            handleCases = listOf(
                "VK-CANBNK-S" to true,
                "JK-CANBNK-S" to true
            )
        )
    }

    private val upiCredit =
        "Dear Customer, Acct XX123 credited with INR 1,000.00 on 18-10-26 from TEST PAYEE; UPI:600000000001; Bal INR 5,000.00-CanaraBank"
    private val upiDebitVpa =
        "Dear Customer, Acct XX123 Dr. INR 250.50 on 18/10/2026 to testshop@ybl; UPI: 600000000005; Bal INR 3,749.50. Not you? SMS BLOCKUPI to 9000000000-CanaraBank"
    private val upiDebitInitials =
        "Dear Customer, Acct XX123 Dr. INR 80.00 on 18/10/2026 to M. K. STORES; UPI: 600000000006; Bal INR 3,669.50. Not you? SMS BLOCKUPI to 9000000000-CanaraBank"
}
