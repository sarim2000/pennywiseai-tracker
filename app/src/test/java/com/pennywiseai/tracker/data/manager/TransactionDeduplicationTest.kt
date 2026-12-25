package com.pennywiseai.tracker.data.manager

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.mapper.toEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class TransactionDeduplicationTest {

    private val baseTime = LocalDateTime.of(2025, 12, 26, 19, 2, 1)

    @Test
    fun `matches same UPI reference from partner and account bank`() {
        val partnerBank = transaction(
            id = 1,
            bankName = "State Bank of India",
            dateTime = baseTime,
            balanceAfter = null
        )
        val accountBank = transaction(
            id = 2,
            bankName = "South Indian Bank",
            dateTime = baseTime.plusMinutes(2),
            balanceAfter = BigDecimal("34567.67")
        )

        assertTrue(TransactionDeduplication.isSameUpiTransaction(partnerBank, accountBank))
        assertTrue(TransactionDeduplication.shouldReplaceWithIncoming(partnerBank, accountBank))
    }

    @Test
    fun `does not replace account bank transaction with partner bank transaction`() {
        val accountBank = transaction(
            id = 1,
            bankName = "South Indian Bank",
            dateTime = baseTime,
            balanceAfter = null
        )
        val partnerBank = transaction(
            id = 2,
            bankName = "State Bank of India",
            dateTime = baseTime.plusMinutes(2),
            balanceAfter = BigDecimal("34567.67")
        )

        assertTrue(TransactionDeduplication.isSameUpiTransaction(accountBank, partnerBank))
        assertFalse(TransactionDeduplication.shouldReplaceWithIncoming(accountBank, partnerBank))
    }

    @Test
    fun `matches within 24 hour duplicate window for unique UPI references`() {
        val first = transaction(id = 1, dateTime = baseTime)
        val later = transaction(id = 2, dateTime = baseTime.plusHours(12))

        assertTrue(TransactionDeduplication.isSameUpiTransaction(first, later))
    }

    @Test
    fun `does not match outside 24 hour duplicate window`() {
        val first = transaction(id = 1, dateTime = baseTime)
        val later = transaction(id = 2, dateTime = baseTime.plusHours(25))

        assertFalse(TransactionDeduplication.isSameUpiTransaction(first, later))
    }

    @Test
    fun `does not match different account with same reference`() {
        val first = transaction(id = 1, accountNumber = "2468")
        val otherAccount = transaction(id = 2, accountNumber = "1357")

        assertFalse(TransactionDeduplication.isSameUpiTransaction(first, otherAccount))
    }

    @Test
    fun `does not match non UPI references`() {
        val first = transaction(id = 1, reference = "ABC123")
        val second = transaction(id = 2, reference = "ABC123")

        assertFalse(TransactionDeduplication.isSameUpiTransaction(first, second))
    }

    @Test
    fun `a second SMS for a paired transfer leg is the same payment, and never replaces the leg`() {
        val leg = transaction(id = 1, balanceAfter = null)
            .copy(transactionType = TransactionType.TRANSFER, transferPairId = "pair", toAccount = "2468", fromAccount = "1357")
        val incoming = transaction(id = 2, dateTime = baseTime.plusMinutes(5))

        assertTrue(TransactionDeduplication.isSameUpiTransaction(leg, incoming))
        assertFalse(TransactionDeduplication.shouldReplaceWithIncoming(leg, incoming))
        // The other direction of the same reference is the partner's own SMS, not a duplicate.
        assertFalse(TransactionDeduplication.isSameUpiTransaction(leg, incoming.copy(transactionType = TransactionType.EXPENSE)))
    }

    @Test
    fun `cleanup does not transitively cluster unrelated transactions`() {
        // A (0m), B (12h), C (25h) -> B is within 24h of A, but C is NOT within 24h of A (earliest of cluster).
        // If clustering was transitive, A, B, C would form a single cluster and C would get deleted.
        // With our fix, C is compared to A (the earliest) and since it is > 24h gap, it forms a new cluster.
        val transactions = listOf(
            transaction(id = 1, dateTime = baseTime),
            transaction(id = 2, dateTime = baseTime.plusHours(12)),
            transaction(id = 3, dateTime = baseTime.plusHours(25))
        )

        // Only 2 (duplicate of 1) should be deleted. 3 should be kept!
        assertEquals(listOf(2L), TransactionDeduplication.duplicateIdsToDelete(transactions))
    }

    @Test
    fun `cleanup keeps earliest transaction per matching time window`() {
        val transactions = listOf(
            transaction(id = 3, dateTime = baseTime.plusMinutes(2)),
            transaction(id = 1, dateTime = baseTime),
            transaction(id = 2, dateTime = baseTime.plusMinutes(1)),
            // Use different UPI reference so 4 is not deduped against 1
            transaction(id = 4, reference = "999888777666", dateTime = baseTime.plusMinutes(10)),
            transaction(id = 5, amount = BigDecimal("15001.00")),
            transaction(id = 6, accountNumber = "1357")
        )

        assertEquals(listOf(2L, 3L), TransactionDeduplication.duplicateIdsToDelete(transactions))
    }

    @Test
    fun `cleanup catches duplicate across midnight within matching window`() {
        val beforeMidnight = LocalDateTime.of(2025, 12, 26, 23, 59, 0)
        val transactions = listOf(
            transaction(id = 1, dateTime = beforeMidnight),
            transaction(id = 2, dateTime = beforeMidnight.plusMinutes(2))
        )

        assertEquals(listOf(2L), TransactionDeduplication.duplicateIdsToDelete(transactions))
    }

    @Test
    fun `cleanup keeps account bank over earlier partner bank duplicate`() {
        val transactions = listOf(
            transaction(
                id = 1,
                bankName = "State Bank of India",
                dateTime = baseTime,
                balanceAfter = null
            ),
            transaction(
                id = 2,
                bankName = "South Indian Bank",
                dateTime = baseTime.plusMinutes(2),
                balanceAfter = BigDecimal("34567.67")
            )
        )

        assertEquals(listOf(1L), TransactionDeduplication.duplicateIdsToDelete(transactions))
    }

    @Test
    fun `cleanup keeps balance bearing transaction when bank priority is equal`() {
        val transactions = listOf(
            transaction(
                id = 1,
                bankName = "South Indian Bank",
                dateTime = baseTime,
                balanceAfter = null
            ),
            transaction(
                id = 2,
                bankName = "South Indian Bank",
                dateTime = baseTime.plusMinutes(1),
                balanceAfter = BigDecimal("34567.67")
            )
        )

        assertEquals(listOf(1L), TransactionDeduplication.duplicateIdsToDelete(transactions))
    }

    @Test
    fun `isSameCharge matches same bank and merchant across channels`() {
        val smsStored = transaction(id = 1, merchantName = "Sample Merchant")
        val notificationStored = transaction(id = 2, merchantName = "sample merchant")

        assertTrue(TransactionDeduplication.isSameCharge(smsStored, notificationStored))
    }

    @Test
    fun `isSameCharge ignores distinct merchants sharing bank and amount`() {
        val first = transaction(id = 1, merchantName = "Coffee Co")
        val second = transaction(id = 2, merchantName = "Grocery Co")

        assertFalse(TransactionDeduplication.isSameCharge(first, second))
    }

    @Test
    fun `isSameCharge ignores other banks`() {
        val first = transaction(id = 1)
        val second = transaction(id = 2, bankName = "State Bank of India")

        assertFalse(TransactionDeduplication.isSameCharge(first, second))
    }

    @Test
    fun `a notification charge the user deleted still blocks its sms on a rescan`() {
        // The worker now passes deleted rows in too; the rule itself must not
        // ignore them, or the deleted charge comes back from the SMS.
        val aliases = setOf("Huntington")
        val deletedNotification = transaction(id = 1, smsSender = "Huntington").copy(isDeleted = true)
        val sms = transaction(id = 2, smsSender = "446622")

        assertTrue(TransactionDeduplication.isBookedByOtherChannel(sms, listOf(deletedNotification), aliases))
    }

    @Test
    fun `sms arriving after the app notification is the same charge`() {
        val aliases = setOf("Huntington")
        val fromNotification = transaction(id = 1, smsSender = "Huntington")
        val sms = transaction(id = 2, smsSender = "446622")

        assertTrue(TransactionDeduplication.isBookedByOtherChannel(sms, listOf(fromNotification), aliases))
    }

    @Test
    fun `notification arriving after the sms is the same charge`() {
        val aliases = setOf("Huntington")
        val fromSms = transaction(id = 1, smsSender = "446622")
        val notification = transaction(id = 2, smsSender = "Huntington")

        assertTrue(TransactionDeduplication.isBookedByOtherChannel(notification, listOf(fromSms), aliases))
    }

    @Test
    fun `alert email after the sms is the same charge, two emails are two charges`() {
        val aliases = com.pennywiseai.tracker.data.email.BankEmailSenders.aliases
        val fromSms = transaction(id = 1, smsSender = "AD-HDFCBK-S")
        val email = transaction(id = 2, smsSender = "HDFC EMAIL")

        assertTrue(TransactionDeduplication.isBookedByOtherChannel(email, listOf(fromSms), aliases))
        assertFalse(TransactionDeduplication.isBookedByOtherChannel(email, listOf(email.copy(id = 3)), aliases))
    }

    @Test
    fun `alert email with the sms reference is the same charge whatever its merchant wording`() {
        val aliases = com.pennywiseai.tracker.data.email.BankEmailSenders.aliases
        val fromSms = transaction(id = 1, smsSender = "AD-HDFCBK-S", merchantName = "Sky Prints")
        val email = transaction(id = 2, smsSender = "HDFC EMAIL", merchantName = "pay.y@okexample")

        assertTrue(TransactionDeduplication.isBookedByOtherChannel(email, listOf(fromSms), aliases))
        assertFalse(
            TransactionDeduplication.isBookedByOtherChannel(email.copy(amount = BigDecimal("1.00")), listOf(fromSms), aliases)
        )
    }

    @Test
    fun `an email and an sms with different UPI references are two payments`() {
        val aliases = setOf("HDFC EMAIL")
        val email = transaction(id = 1, bankName = "HDFC Bank", accountNumber = "1234", smsSender = "HDFC EMAIL").copy(reference = "123456789012")
        val sms = transaction(id = 2, bankName = "HDFC Bank", accountNumber = "1234", smsSender = "VM-HDFCBK").copy(reference = "123456789013")
        assertFalse(TransactionDeduplication.isBookedByOtherChannel(sms, listOf(email), aliases))
        assertTrue(TransactionDeduplication.isBookedByOtherChannel(sms.copy(reference = null), listOf(email), aliases))
    }

    @Test
    fun `the other side of a transfer shares the reference but is kept`() {
        val aliases = com.pennywiseai.tracker.data.email.BankEmailSenders.aliases
        val debitSms = transaction(id = 1, smsSender = "AD-HDFCBK-S", merchantName = "Self").copy(accountNumber = null, transactionType = TransactionType.EXPENSE)
        val creditEmail = transaction(id = 2, smsSender = "HDFC EMAIL", merchantName = "Own").copy(transactionType = TransactionType.INCOME)

        assertFalse(TransactionDeduplication.isBookedByOtherChannel(creditEmail, listOf(debitSms), aliases))
        assertFalse(
            TransactionDeduplication.isBookedByOtherChannel(
                creditEmail.copy(transactionType = TransactionType.EXPENSE, bankName = "ICICI Bank"), listOf(debitSms), aliases
            )
        )
    }

    @Test
    fun `two identical sms charges are both kept`() {
        // Two real purchases a minute apart — only a row from the other channel counts.
        val aliases = setOf("Huntington")
        val firstSms = transaction(id = 1, smsSender = "446622")
        val secondSms = transaction(id = 2, smsSender = "446622")

        assertFalse(TransactionDeduplication.isBookedByOtherChannel(secondSms, listOf(firstSms), aliases))
    }

    @Test
    fun `two identical notifications are not cross-channel duplicates`() {
        val aliases = setOf("Huntington")
        val first = transaction(id = 1, smsSender = "Huntington")
        val second = transaction(id = 2, smsSender = "Huntington")

        assertFalse(TransactionDeduplication.isBookedByOtherChannel(second, listOf(first), aliases))
    }

    @Test
    fun `same charge on a different account is kept`() {
        val aliases = setOf("Huntington")
        val fromNotification = transaction(id = 1, smsSender = "Huntington", accountNumber = "1111")
        val smsOtherAccount = transaction(id = 2, smsSender = "446622", accountNumber = "2222")

        assertFalse(TransactionDeduplication.isBookedByOtherChannel(smsOtherAccount, listOf(fromNotification), aliases))
    }

    @Test
    fun `equal amounts in different currencies are different charges`() {
        val gbp = transaction(id = 1, currency = "GBP")
        val eur = transaction(id = 2, currency = "EUR")

        assertFalse(TransactionDeduplication.isSameCharge(gbp, eur))
    }

    // --- #886 / #888: repairing amounts an older parser got wrong ---------------

    @Test
    fun `dropped decimals are a parse artifact`() {
        val stored = transaction(id = 1, amount = BigDecimal("11348"))
        val fresh = transaction(id = 2, amount = BigDecimal("11348.7"))

        assertTrue(TransactionDeduplication.isParseArtifact(stored, fresh))
    }

    @Test
    fun `the available limit stored as the amount is a parse artifact`() {
        val body = "Spent USD 100 Axis Bank Card no. XX0000 IST TEST / Avl Limit: INR 57888.3 Not you?"
        val stored = transaction(id = 1, amount = BigDecimal("57888.3"), smsBody = body)
        val fresh = transaction(id = 2, amount = BigDecimal("100"), currency = "USD", smsBody = body)

        assertTrue(TransactionDeduplication.isParseArtifact(stored, fresh))
    }

    @Test
    fun `a truncated limit stored as the amount is a parse artifact too`() {
        val body = "Spent USD 100 Axis Bank Card no. XX0000 IST TEST / Avl Limit: INR 57888.3 Not you?"
        val stored = transaction(id = 1, amount = BigDecimal("57888"), smsBody = body)
        val fresh = transaction(id = 2, amount = BigDecimal("100"), currency = "USD", smsBody = body)

        assertTrue(TransactionDeduplication.isParseArtifact(stored, fresh))
    }

    @Test
    fun `an amount the user edited is left alone`() {
        // Not a truncation of the fresh read and not a limit in the SMS.
        val body = "Rs.500.00 debited from A/c XX1111 to TEST"
        val stored = transaction(id = 1, amount = BigDecimal("450.00"), smsBody = body)
        val fresh = transaction(id = 2, amount = BigDecimal("500.00"), smsBody = body)

        assertFalse(TransactionDeduplication.isParseArtifact(stored, fresh))
    }

    @Test
    fun `an identical read needs no correction`() {
        val stored = transaction(id = 1, amount = BigDecimal("500.00"))
        val fresh = transaction(id = 2, amount = BigDecimal("500.00"))

        assertFalse(TransactionDeduplication.isParseArtifact(stored, fresh))
    }

    private fun transaction(
        id: Long,
        amount: BigDecimal = BigDecimal("15000.00"),
        accountNumber: String = "2468",
        bankName: String = "South Indian Bank",
        reference: String = "111222333444",
        dateTime: LocalDateTime = baseTime,
        balanceAfter: BigDecimal? = BigDecimal("34567.67"),
        merchantName: String = "Sample Merchant",
        smsSender: String = "SIBSMS",
        currency: String = "INR",
        smsBody: String = "sample sms"
    ): TransactionEntity = TransactionEntity(
        id = id,
        amount = amount,
        merchantName = merchantName,
        category = "Others",
        transactionType = TransactionType.INCOME,
        dateTime = dateTime,
        smsBody = smsBody,
        bankName = bankName,
        smsSender = smsSender,
        accountNumber = accountNumber,
        balanceAfter = balanceAfter,
        transactionHash = "hash-$id",
        currency = currency,
        reference = reference
    )

    @Test
    fun `each duplicate maps to the row kept in its place`() {
        val transactions = listOf(
            transaction(id = 3, dateTime = baseTime.plusMinutes(2)),
            transaction(id = 1, dateTime = baseTime),
            transaction(id = 2, dateTime = baseTime.plusMinutes(1)),
        )
        assertEquals(mapOf(2L to 1L, 3L to 1L), TransactionDeduplication.duplicatesToKeepers(transactions))
    }

    @Test
    fun `a re-posted notification with changed text is the same charge`() {
        val saved = transaction(id = 1, smsSender = "Huntington", smsBody = "Spent 50 at Sample Merchant")
        val reposted = transaction(id = 2, smsSender = "Huntington", smsBody = "Spent 50.00 at Sample Merchant (updated)")

        assertTrue(TransactionDeduplication.isSameSourceCharge(saved, reposted))
    }

    @Test
    fun `charges from different source accounts a rule moved to one account stay separate`() {
        fun charge(account: String) = com.pennywiseai.parser.core.bank.HuntingtonBankParser().parse(
            "Huntington Heads Up. We processed an ACH withdrawal: \$50.00 at Juice Shop. Acct CK$account has a \$100.00 bal.",
            "HUNTINGTON BANK",
            1764151200000L,
        )!!.toEntity()
        // The first was moved to another account by a rule; its message still says 4321.
        val saved = charge("4321").copy(id = 7, accountNumber = "9876")

        assertTrue(TransactionDeduplication.isSameSourceCharge(saved, charge("4321")))
        assertFalse(TransactionDeduplication.isSameSourceCharge(saved, charge("8765")))
    }
}
