package com.pennywiseai.tracker.data.manager

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class TransactionDeduplicationEmailTest {

    private fun baseTx(
        id: Long = 1L,
        amount: String = "96.00",
        merchant: String = "Sample Bistro",
        bank: String = "HDFC Bank",
        accountLast4: String? = "7890",
        reference: String? = null,
        sender: String? = "VM-HDFCBK-S",
        dateTime: LocalDateTime = LocalDateTime.of(2026, 12, 1, 18, 12, 6),
        type: TransactionType = TransactionType.EXPENSE
    ): TransactionEntity = TransactionEntity(
        id = id,
        amount = BigDecimal(amount),
        merchantName = merchant,
        category = "Food & Dining",
        transactionType = type,
        dateTime = dateTime,
        bankName = bank,
        accountNumber = accountLast4,
        reference = reference,
        smsSender = sender,
        smsBody = "Sample body",
        transactionHash = "hash-$id"
    )

    @Test
    fun `same UPI reference across SMS and Email is confident duplicate in both arrival orders`() {
        val sms = baseTx(
            id = 10L,
            merchant = "Sodexo",
            reference = "1873434109474",
            sender = "VM-HDFCBK-S",
            dateTime = LocalDateTime.of(2026, 12, 1, 18, 10, 0)
        )
        val email = baseTx(
            id = 11L,
            merchant = "Sodexo MacD",
            reference = "1873434109474",
            sender = EmailChannelTag.encodeSender("alerts@hdfcbank.bank.in"),
            dateTime = LocalDateTime.of(2026, 12, 1, 12, 0, 0)
        )

        val emailSecond = TransactionDeduplication.evaluateSmsEmailMatch(
            existing = sms,
            incoming = email,
            incomingIsEmail = true,
            incomingDateOnlyPrecision = true
        )
        assertTrue(emailSecond is TransactionDeduplication.CrossChannelVerdict.ConfidentDuplicate)

        val smsSecond = TransactionDeduplication.evaluateSmsEmailMatch(
            existing = email,
            incoming = sms,
            incomingIsEmail = false,
            incomingDateOnlyPrecision = false
        )
        assertTrue(smsSecond is TransactionDeduplication.CrossChannelVerdict.ConfidentDuplicate)
    }

    @Test
    fun `different UPI references with identical amount on same day are distinct`() {
        val sms = baseTx(
            reference = "111122223333",
            sender = "VM-HDFCBK-S"
        )
        val email = baseTx(
            reference = "999988887777",
            sender = EmailChannelTag.encodeSender("alerts@hdfcbank.bank.in")
        )

        val verdict = TransactionDeduplication.evaluateSmsEmailMatch(
            existing = sms,
            incoming = email,
            incomingIsEmail = true
        )
        assertTrue(verdict is TransactionDeduplication.CrossChannelVerdict.Distinct)
    }

    @Test
    fun `unlinked card vs bank account last4 mismatch stays distinct without conflicting prompt`() {
        val sms = baseTx(
            amount = "106.00",
            merchant = "CAFE HUB",
            accountLast4 = "7890",
            reference = null,
            sender = "VM-HDFCBK-S",
            dateTime = LocalDateTime.of(2026, 12, 1, 10, 0, 0)
        )
        val email = baseTx(
            amount = "106.00",
            merchant = "CAFE HUB",
            accountLast4 = "0987",
            reference = null,
            sender = EmailChannelTag.encodeSender("alerts@hdfcbank.bank.in"),
            dateTime = LocalDateTime.of(2026, 12, 1, 10, 1, 0)
        )

        val unlinked = TransactionDeduplication.evaluateSmsEmailMatch(
            existing = sms,
            incoming = email,
            incomingIsEmail = true
        )
        assertTrue(unlinked is TransactionDeduplication.CrossChannelVerdict.Distinct)

        // When card 0987 is linked to account 7890, both resolve as confident duplicate automatically.
        val linked = TransactionDeduplication.evaluateSmsEmailMatch(
            existing = sms,
            incoming = email,
            incomingIsEmail = true,
            incomingLinkedAccounts = setOf("7890")
        )
        assertTrue(linked is TransactionDeduplication.CrossChannelVerdict.ConfidentDuplicate)
    }

    @Test
    fun `small transaction under 500 with VPA in email body vs VPA merchant in SMS auto-merges`() {
        val sms = baseTx(
            amount = "96.00",
            merchant = "paytmqr1234@ptys",
            accountLast4 = "7890",
            reference = null,
            sender = "VM-HDFCBK-S",
            dateTime = LocalDateTime.of(2026, 12, 1, 10, 0, 0)
        ).copy(smsBody = "Sent Rs.96.00 from HDFC Bank A/c 7890 To paytmqr1234@ptys")

        val email = baseTx(
            amount = "96.00",
            merchant = "Chai Point",
            accountLast4 = "7890",
            reference = null,
            sender = EmailChannelTag.encodeSender("alerts@hdfcbank.bank.in"),
            dateTime = LocalDateTime.of(2026, 12, 1, 10, 25, 0)
        ).copy(smsBody = "Rs.96.00 is debited from your account ending 7890 towards VPA paytmqr1234@ptys (Chai Point)")

        val verdict = TransactionDeduplication.evaluateSmsEmailMatch(
            existing = sms,
            incoming = email,
            incomingIsEmail = true
        )
        assertTrue(verdict is TransactionDeduplication.CrossChannelVerdict.ConfidentDuplicate)
    }

    @Test
    fun `same bank card merchant and tight timestamp without ref is confident duplicate`() {
        val sms = baseTx(
            amount = "262.70",
            merchant = "Andaaa Khayllalo",
            accountLast4 = "0987",
            reference = null,
            sender = "VM-HDFCBK-S",
            dateTime = LocalDateTime.of(2026, 12, 1, 4, 13, 20)
        )
        val email = baseTx(
            amount = "262.70",
            merchant = "ANDAAA KHAYLLALO",
            accountLast4 = "0987",
            reference = null,
            sender = EmailChannelTag.encodeSender("alerts@hdfcbank.bank.in"),
            dateTime = LocalDateTime.of(2026, 12, 1, 4, 13, 26)
        )

        val verdict = TransactionDeduplication.evaluateSmsEmailMatch(
            existing = sms,
            incoming = email,
            incomingIsEmail = true
        )
        assertTrue(verdict is TransactionDeduplication.CrossChannelVerdict.ConfidentDuplicate)
    }

    @Test
    fun `same channel transactions are ignored by SMS-Email evaluator`() {
        val sms1 = baseTx(id = 1L, sender = "VM-HDFCBK-S")
        val sms2 = baseTx(id = 2L, sender = "AD-HDFCBK-S")

        val verdict = TransactionDeduplication.evaluateSmsEmailMatch(
            existing = sms1,
            incoming = sms2,
            incomingIsEmail = false
        )
        assertTrue(verdict is TransactionDeduplication.CrossChannelVerdict.Distinct)
    }

    @Test
    fun `high value INR transaction above 500 with matching merchant word within 2h is lenient confident duplicate`() {
        val sms = baseTx(
            id = 20L,
            amount = "5000.00",
            merchant = "Amazon Retail",
            accountLast4 = "7890",
            reference = "111122223333",
            sender = "VM-HDFCBK-S",
            dateTime = LocalDateTime.of(2026, 12, 1, 10, 0, 0)
        )
        val email = baseTx(
            id = 21L,
            amount = "5000.00",
            merchant = "AMAZON PAY INDIA",
            accountLast4 = "0987",
            reference = "999988887777",
            sender = EmailChannelTag.encodeSender("alerts@hdfcbank.bank.in"),
            dateTime = LocalDateTime.of(2026, 12, 1, 11, 45, 0)
        )

        val verdict = TransactionDeduplication.evaluateSmsEmailMatch(
            existing = sms,
            incoming = email,
            incomingIsEmail = true
        )
        assertTrue(verdict is TransactionDeduplication.CrossChannelVerdict.ConfidentDuplicate)
    }

    @Test
    fun `transaction beyond 2h or unrelated merchant separates cleanly as distinct`() {
        val sms = baseTx(
            id = 22L,
            amount = "5000.00",
            merchant = "Amazon Retail",
            accountLast4 = "7890",
            reference = null,
            sender = "VM-HDFCBK-S",
            dateTime = LocalDateTime.of(2026, 12, 1, 10, 0, 0)
        )
        val emailLate = baseTx(
            id = 23L,
            amount = "5000.00",
            merchant = "Amazon India",
            accountLast4 = "0987",
            reference = null,
            sender = EmailChannelTag.encodeSender("alerts@hdfcbank.bank.in"),
            dateTime = LocalDateTime.of(2026, 12, 1, 12, 30, 0)
        )
        val emailOtherMerchant = baseTx(
            id = 24L,
            amount = "5000.00",
            merchant = "Flipkart",
            accountLast4 = "0987",
            reference = null,
            sender = EmailChannelTag.encodeSender("alerts@hdfcbank.bank.in"),
            dateTime = LocalDateTime.of(2026, 12, 1, 10, 15, 0)
        )

        assertTrue(
            TransactionDeduplication.evaluateSmsEmailMatch(sms, emailLate, incomingIsEmail = true)
                is TransactionDeduplication.CrossChannelVerdict.Distinct
        )
        assertTrue(
            TransactionDeduplication.evaluateSmsEmailMatch(sms, emailOtherMerchant, incomingIsEmail = true)
                is TransactionDeduplication.CrossChannelVerdict.Distinct
        )
    }

    @Test
    fun `selectSortedCrossChannelCandidates prioritizes closest timestamp first`() {
        val incoming = baseTx(
            id = 100L,
            dateTime = LocalDateTime.of(2026, 12, 10, 12, 53, 0),
            sender = "VM-HDFCBK-S"
        )
        val emailMorning = baseTx(
            id = 1L,
            dateTime = LocalDateTime.of(2026, 12, 10, 11, 4, 0),
            sender = EmailChannelTag.encodeSender("alerts@hdfcbank.bank.in")
        )
        val emailMidday = baseTx(
            id = 2L,
            dateTime = LocalDateTime.of(2026, 12, 10, 12, 49, 0),
            sender = EmailChannelTag.encodeSender("alerts@hdfcbank.bank.in")
        )
        val emailEvening = baseTx(
            id = 3L,
            dateTime = LocalDateTime.of(2026, 12, 10, 20, 34, 0),
            sender = EmailChannelTag.encodeSender("alerts@hdfcbank.bank.in")
        )

        val sorted = TransactionDeduplication.selectSortedCrossChannelCandidates(
            incoming = incoming,
            candidates = listOf(emailMorning, emailEvening, emailMidday)
        )
        org.junit.Assert.assertEquals(listOf(2L, 1L, 3L), sorted.map { it.id })
    }
}
