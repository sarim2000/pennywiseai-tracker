package com.pennywiseai.parser.core.email.impl

import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.email.EmailParserFactory
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal

class HdfcEmailParserTest {

    private val hdfcSender = "alerts@hdfcbank.bank.in"

    @Test
    fun `parses upi debit with vpa and merchant in parentheses`() {
        val html = """
            <td>Dear Customer,<br>Rs.96.00 is debited from your account ending 4321 towards VPA demo1111@ptybl (Sample Bistro) on 03-12-23. UPI transaction reference no.: 1873434109474.</td>
        """.trimIndent()

        val tx = EmailParserFactory.parseEmail(
            subject = "❗ You have done a UPI txn. Check details!",
            body = html,
            sender = hdfcSender,
            timestamp = 1796128926000L
        )

        assertNotNull(tx)
        assertEquals(BigDecimal("96.00"), tx!!.amount)
        assertEquals(TransactionType.EXPENSE, tx.type)
        assertEquals("Sample Bistro", tx.merchant)
        assertEquals("4321", tx.accountLast4)
        assertEquals("1873434109474", tx.reference)
        assertEquals("HDFC Bank", tx.bankName)
        assertEquals(1796128926000L, tx.timestamp)

        // When no arrival timestamp is provided (timestamp = 0L), falls back to body date as last resort
        val fallbackOnly = EmailParserFactory.parseEmailDetailed(
            subject = "❗ You have done a UPI txn. Check details!",
            body = html,
            sender = hdfcSender,
            timestamp = 0L
        )
        assertTrue(fallbackOnly.usedBodyDateOnly)
        val local = Instant.fromEpochMilliseconds(fallbackOnly.transaction!!.timestamp).toLocalDateTime(TimeZone.currentSystemDefault())
        assertEquals(2023, local.year)
        assertEquals(12, local.monthNumber)
        assertEquals(3, local.dayOfMonth)
    }

    @Test
    fun `parses upi debit with vpa only`() {
        val body = "Rs.10.00 has been debited from account **4321 to VPA utility.bill@icici on 10-06-23. Your UPI transaction reference number is 554544545445."
        val tx = EmailParserFactory.parseEmail(
            subject = "Account update for your Bank A / c",
            body = body,
            sender = hdfcSender
        )

        assertNotNull(tx)
        assertEquals(BigDecimal("10.00"), tx!!.amount)
        assertEquals(TransactionType.EXPENSE, tx.type)
        assertEquals("utility.bill@icici", tx.merchant)
        assertEquals("4321", tx.accountLast4)
        assertEquals("554544545445", tx.reference)
    }

    @Test
    fun `parses upi account to account transfer debit`() {
        val body = "Rs.20000.00 has been debited from account **4321 to account **2330 on 22-04-23.Your UPI transaction reference number is 669696976545."
        val tx = EmailParserFactory.parseEmail(
            subject = "Account update for your Bank A / c",
            body = body,
            sender = hdfcSender
        )

        assertNotNull(tx)
        assertEquals(BigDecimal("20000.00"), tx!!.amount)
        assertEquals(TransactionType.EXPENSE, tx.type)
        assertEquals("4321", tx.fromAccount)
        assertEquals("2330", tx.toAccount)
        assertEquals("4321", tx.accountLast4)
        assertEquals("669696976545", tx.reference)
    }

    @Test
    fun `parses upi credit alert`() {
        val html = """
            <td align=
            =3D"left">Dear Customer,<br>We're w=
            riting to inform you that Rs.40.00 has been successfully credited to your =
            HDFC Bank account ending in 4321.<br>Transaction Details: <br>a. Date: 1=
            8-11-20 <br>b. Sender: ALEX DOE (VPA: sample9187@okicici) <br>c. UPI Ref=
            erence No.: 786288766786 <br></td>
        """.trimIndent()

        val tx = EmailParserFactory.parseEmail(
            subject = "View: Account update for your Bank A/c",
            body = html,
            sender = hdfcSender
        )

        assertNotNull(tx)
        assertEquals(BigDecimal("40.00"), tx!!.amount)
        assertEquals(TransactionType.INCOME, tx.type)
        assertEquals("ALEX DOE", tx.merchant)
        assertEquals("4321", tx.accountLast4)
        assertEquals("786288766786", tx.reference)
    }

    @Test
    fun `parses umrn auto debit mandate`() {
        val body = "<html><body><p>Rs.3000.00 has been debited from Demo Bank Account Number XXXXXXXXXX4321 towards ACME CORP/NFB1234567 with UMRN DEMO2488511214417725 on 16-Nov-2026.</p></body></html>"
        val tx = EmailParserFactory.parseEmail(
            subject = "Account update for your Bank A / c",
            body = body,
            sender = hdfcSender
        )

        assertNotNull(tx)
        assertEquals(BigDecimal("3000.00"), tx!!.amount)
        assertEquals(TransactionType.EXPENSE, tx.type)
        assertEquals("ACME CORP/NFB1234567", tx.merchant)
        assertEquals("DEMO2488511214417725", tx.reference)
        assertEquals("4321", tx.accountLast4)
    }

    @Test
    fun `parses debit card spend format A and format B with exact body datetime`() {
        val bodyA = """
            <td align==3D"left">Rs.106.00 is debited from your Demo Bank Debit Card ending 0987 at CAFE HUB on 15 Jun, 2021 at 05:03:24.</td>
        """.trimIndent()
        // When arrival timestamp is valid, it takes precedence over body date/time
        val resultWithArrival = EmailParserFactory.parseEmailDetailed(
            subject = "Rs.106.00 debited via Debit Card **0987",
            body = bodyA,
            sender = hdfcSender,
            timestamp = 1796128926000L
        )
        assertNotNull(resultWithArrival.transaction)
        assertEquals(1796128926000L, resultWithArrival.transaction!!.timestamp)

        // When arrival timestamp is absent (0L), falls back to exact body datetime
        val resultA = EmailParserFactory.parseEmailDetailed(
            subject = "Rs.106.00 debited via Debit Card **0987",
            body = bodyA,
            sender = hdfcSender,
            timestamp = 0L
        )
        assertNotNull(resultA.transaction)
        assertFalse(resultA.usedBodyDateOnly)
        assertTrue(resultA.transaction!!.isFromCard)
        assertEquals("0987", resultA.transaction!!.accountLast4)
        assertEquals("CAFE HUB", resultA.transaction!!.merchant)
        assertEquals(TransactionType.EXPENSE, resultA.transaction!!.type)

        val localA = Instant.fromEpochMilliseconds(resultA.transaction!!.timestamp)
            .toLocalDateTime(TimeZone.currentSystemDefault())
        assertEquals(2021, localA.year)
        assertEquals(6, localA.monthNumber)
        assertEquals(15, localA.dayOfMonth)
        assertEquals(5, localA.hour)
        assertEquals(3, localA.minute)
        assertEquals(24, localA.second)

        val bodyB = "Thank you for using Demo Bank Debit Card ending with 0987 for Rs. 173.00 at ONLINE STORE on 14-07-2020 00:50:18."
        val txB = EmailParserFactory.parseEmail(
            subject = "Transaction Alert: Check details now!",
            body = bodyB,
            sender = hdfcSender
        )
        assertNotNull(txB)
        assertEquals(BigDecimal("173.00"), txB!!.amount)
        assertEquals("ONLINE STORE", txB.merchant)
        assertTrue(txB.isFromCard)
    }

    @Test
    fun `parses debit card reversal as income`() {
        val body = "We note that a transaction for Rs 97.80, on your Demo Bank Debit Card ending 0987 at CLOUD SERVICE on 20-01-2026 01:40:41 is reversed."
        val tx = EmailParserFactory.parseEmail(
            subject = "Transaction Alert: Check details now!",
            body = body,
            sender = hdfcSender
        )

        assertNotNull(tx)
        assertEquals(BigDecimal("97.80"), tx!!.amount)
        assertEquals(TransactionType.INCOME, tx.type)
        assertEquals("CLOUD SERVICE", tx.merchant)
        assertTrue(tx.isFromCard)
        assertEquals("0987", tx.accountLast4)
    }

    @Test
    fun `parses cheque cleared debit`() {
        val html = "<td>We would like to inform you that cheque no. 000000123456 has been successfully cleared,  and an amount of Rs. INR 3,529.00 has been deducted from your account ending XX4321</td>"
        val tx = EmailParserFactory.parseEmail(
            subject = "View: Account update for your Bank A/c",
            body = html,
            sender = hdfcSender,
            timestamp = 1796128926000L
        )

        assertNotNull(tx)
        assertEquals(BigDecimal("3529.00"), tx!!.amount)
        assertEquals(TransactionType.EXPENSE, tx.type)
        assertEquals("Cheque #000000123456", tx.merchant)
        assertEquals("000000123456", tx.reference)
        assertEquals("4321", tx.accountLast4)
    }

    @Test
    fun `supports blank sender when subject matches known HDFC alert and rejects other banks`() {
        val body = "Rs.250.00 is debited from your Demo Bank Debit Card ending 0987 at BOOKSTORE on 15 Jun, 2024 at 10:11:12."
        val parsedWithBlankSender = EmailParserFactory.parseEmail(
            subject = "Rs.250.00 debited via Debit Card **0987",
            body = body,
            sender = ""
        )
        assertNotNull(parsedWithBlankSender)

        val rejectedOtherBank = EmailParserFactory.parseEmail(
            subject = "Transaction Alert: Check details now!",
            body = body,
            sender = "alerts@icicibank.com"
        )
        assertNull(rejectedOtherBank)
    }

    @Test
    fun `returns null for promotional email without transaction details`() {
        val tx = EmailParserFactory.parseEmail(
            subject = "Pre-approved loan offer",
            body = "Apply now for instant personal loan up to Rs. 5,00,000!",
            sender = hdfcSender
        )
        assertNull(tx)
    }

    @Test
    fun `detects investment transactions from mutual fund clearing corporations, brokers, and SIPs`() {
        val upiGroww = "Rs.5000.00 is debited from your account ending 4321 towards VPA groww@okaxis (Groww Mutual Fund) on 03-12-26. UPI transaction reference no.: 1873434109999."
        val txGroww = EmailParserFactory.parseEmail(
            subject = "❗ You have done a UPI txn. Check details!",
            body = upiGroww,
            sender = hdfcSender
        )
        assertNotNull(txGroww)
        assertEquals(TransactionType.INVESTMENT, txGroww!!.type)

        val umrnIccl = "Rs.3000.00 has been debited from Demo Bank Account Number XXXXXXXXXX4321 towards INDIAN CLEARING CORPORATION LIMITED with UMRN DEMO2488511214417725 on 16-Nov-2026."
        val txIccl = EmailParserFactory.parseEmail(
            subject = "Account update for your Bank A / c",
            body = umrnIccl,
            sender = hdfcSender
        )
        assertNotNull(txIccl)
        assertEquals(TransactionType.INVESTMENT, txIccl!!.type)
        assertEquals("INDIAN CLEARING CORPORATION", txIccl.merchant)
    }

    @Test
    fun `parses credit card spend with available limit and balance and skips non-transaction notices`() {
        val ccBody = "Rs.1,250.00 is debited from your HDFC Bank Credit Card ending 5678 at URBAN CAFE PVT LTD on 15 Jun, 2026 at 12:30:00. Available Credit Limit: Rs. 45,000.00."
        val ccTx = EmailParserFactory.parseEmail(
            subject = "Transaction Alert: Check details now!",
            body = ccBody,
            sender = hdfcSender
        )
        assertNotNull(ccTx)
        assertEquals(TransactionType.CREDIT, ccTx!!.type)
        assertTrue(ccTx.isFromCard)
        assertEquals("5678", ccTx.accountLast4)
        assertEquals("URBAN CAFE", ccTx.merchant)
        assertEquals(BigDecimal("45000.00"), ccTx.creditLimit)

        val futureAutoDebit = EmailParserFactory.parseEmail(
            subject = "Account update for your Bank A/c",
            body = "Rs.1,500.00 will be auto-debited from your account ending 4321 towards CLOUD CORP on 20-Dec-2026.",
            sender = hdfcSender
        )
        assertNull(futureAutoDebit)
    }

    @Test
    fun `exposes supported sender filters and parses valid sender regardless of custom subject`() {
        val filters = EmailParserFactory.getSupportedSenderFilters()
        assertTrue(filters.contains("hdfcbank.bank.in"))
        assertTrue(EmailParserFactory.isSupportedSender("HDFC Bank <alerts@hdfcbank.bank.in>"))
        assertFalse(EmailParserFactory.isSupportedSender("friend.hdfc@gmail.com"))

        val body = "Rs.250.00 is debited from your account ending 4321 towards VPA coffee@okaxis (Cafe) on 03-12-26. UPI transaction reference no.: 998877665544."
        val parsed = EmailParserFactory.parseEmail(
            subject = "Custom Notification Subject",
            body = body,
            sender = "alerts@hdfcbank.net"
        )
        assertNotNull(parsed)
        assertEquals(BigDecimal("250.00"), parsed!!.amount)

        val rejectedSender = EmailParserFactory.parseEmail(
            subject = "Transaction Alert",
            body = body,
            sender = "friend.hdfc@gmail.com"
        )
        assertNull(rejectedSender)
    }

    @Test
    fun `detects INDMoney and Indian Clearing Corp emails as INVESTMENT`() {
        val indMoneyBody = "Rs.2,500.00 has been debited from account **4321 to VPA indmoney@icici (INDMoney) on 03-12-26. UPI transaction reference no.: 123456789012."
        val indMoneyTx = EmailParserFactory.parseEmail(
            subject = "❗ You have done a UPI txn. Check details!",
            body = indMoneyBody,
            sender = hdfcSender
        )
        assertNotNull(indMoneyTx)
        assertEquals(TransactionType.INVESTMENT, indMoneyTx!!.type)

        val clearingCorpBody = "Rs.5,000.00 is debited from your HDFC Bank Debit Card ending 4321 at INDIAN CLEARING CORP on 03 Dec, 2026 at 10:15:00."
        val icclTx = EmailParserFactory.parseEmail(
            subject = "Transaction Alert",
            body = clearingCorpBody,
            sender = hdfcSender
        )
        assertNotNull(icclTx)
        assertEquals(TransactionType.INVESTMENT, icclTx!!.type)
    }

    @Test
    fun `preserves arrival timestamp across midnight instead of resetting to previous day noon`() {
        val upiLateNightNotice = "Rs.500.00 is debited from your account ending 4321 towards VPA vendor@okaxis (Merchant) on 10-12-26. UPI transaction reference no.: 123456789099."
        // 2026-12-11T06:07:11+05:30 in epoch millis
        val arrivalMillis = 1796949431000L
        val detailed = EmailParserFactory.parseEmailDetailed(
            subject = "❗ You have done a UPI txn. Check details!",
            body = upiLateNightNotice,
            sender = hdfcSender,
            timestamp = arrivalMillis
        )
        assertNotNull(detailed.transaction)
        assertEquals(arrivalMillis, detailed.transaction!!.timestamp)
        assertFalse(detailed.usedBodyDateOnly)
    }
}
