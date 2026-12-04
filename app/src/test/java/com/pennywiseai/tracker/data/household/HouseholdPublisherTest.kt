package com.pennywiseai.tracker.data.household

import com.pennywiseai.tracker.data.database.entity.HouseholdEntryEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdShareDelay
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.household.HouseholdPublisher.Candidate
import com.pennywiseai.tracker.data.household.HouseholdPublisher.Mine
import com.pennywiseai.tracker.data.household.HouseholdPublisher.Op
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

/** Which of my transactions become household entries, and when (synthetic data). */
class HouseholdPublisherTest {
    private val hh = "6a1c0f8e00004000800000000000000a"
    private val me = "00000000-0000-4000-8000-00000000000a"
    private val now = 1_780_000_000_000

    private fun candidate(id: Long, amount: String = "12.5", delay: HouseholdShareDelay = HouseholdShareDelay.NOW) =
        Candidate(id, amount, "AED", "Corner Market", now - 60_000, delay)

    private fun entry(txId: Long?, revision: Long, amount: String = "12.5") = HouseholdEntryEntity(
        uid = "e-$txId-$revision", householdId = hh, authorMemberUid = me, revision = revision,
        amount = BigDecimal(amount), currency = "AED", merchant = "Corner Market", occurredAt = now - 60_000, originTransactionId = txId,
        signature = if (revision > 0) byteArrayOf(1) else null
    )

    private fun plan(candidates: List<Candidate>, mine: List<Mine> = emptyList()) = HouseholdPublisher.plan(hh, me, candidates, mine, now)

    @Test
    fun `a new shared expense waits for its account's delay`() {
        val ops = plan(listOf(candidate(1), candidate(2, delay = HouseholdShareDelay.DELAY_15), candidate(3, delay = HouseholdShareDelay.ASK)))
            .map { it as Op.Queue }
        assertEquals(listOf(now, now + 15 * 60_000, null), ops.map { it.notBefore })
        assertTrue(ops.all { it.entry.revision == 0L && it.entry.authorMemberUid == me && !it.entry.tombstone })
    }

    @Test
    fun `an unchanged transaction queues nothing, an edit goes out now`() {
        assertEquals(emptyList<Op>(), plan(listOf(candidate(1)), listOf(Mine(entry(1, 3), false))))
        val edit = plan(listOf(candidate(1, amount = "20")), listOf(Mine(entry(1, 3), false))).single() as Op.Queue
        assertEquals("20", edit.entry.amount.toPlainString())
        assertEquals(now, edit.notBefore)
        assertFalse(edit.keepQueuedTime)
        // Still held by its delay: the edit keeps the time it was queued for.
        assertTrue((plan(listOf(candidate(1, amount = "20")), listOf(Mine(entry(1, 0), false))).single() as Op.Queue).keepQueuedTime)
    }

    @Test
    fun `a deleted or retyped transaction is dropped if unpublished and tombstoned if published`() {
        val ops = plan(emptyList(), listOf(Mine(entry(1, 0), true), Mine(entry(2, 4), true), Mine(entry(null, 2), true)))
        assertEquals(Op.Drop("e-1-0"), ops[0])
        assertTrue((ops[1] as Op.Queue).entry.tombstone)
        assertTrue((ops[2] as Op.Queue).entry.tombstone)
    }

    @Test
    fun `turning sharing off withdraws only what never left`() {
        val ops = plan(emptyList(), listOf(Mine(entry(1, 0), false), Mine(entry(2, 4), false)))
        assertEquals(listOf<Op>(Op.Drop("e-1-0"), Op.Withdraw("e-2-4")), ops)
    }

    @Test
    fun `a first attempt can still be held and an ambiguous deletion reveals no purchase data`() {
        val attempted = entry(1, 1).copy(signature = null, possiblyReleased = true)
        val held = plan(listOf(candidate(1, amount = "20", delay = HouseholdShareDelay.ASK)), listOf(Mine(attempted, false))).single() as Op.Queue
        assertNull(held.notBefore)
        assertTrue(held.keepQueuedTime)
        val removed = plan(emptyList(), listOf(Mine(attempted, true))).single() as Op.Queue
        assertTrue(removed.entry.tombstone)
        assertEquals(BigDecimal.ZERO, removed.entry.amount)
        assertEquals("", removed.entry.merchant)
        assertEquals(0L, removed.entry.occurredAt)
    }

    @Test
    fun `marking a transaction Mine takes it back, a new category re-sends it`() {
        assertTrue(HouseholdPublisher.originGone(false, TransactionType.EXPENSE, choice = false))
        assertFalse(HouseholdPublisher.originGone(false, TransactionType.EXPENSE, choice = true))
        val published = entry(1, 3)
        assertTrue((plan(emptyList(), listOf(Mine(published, true))).single() as Op.Queue).entry.tombstone)
        val recategorized = plan(listOf(candidate(1).copy(category = "c-food")), listOf(Mine(published, false))).single() as Op.Queue
        assertEquals("c-food", recategorized.entry.householdCategoryUid)
        assertEquals(now, recategorized.notBefore)
    }

    @Test
    fun `only spending publishes`() {
        assertFalse(HouseholdPublisher.originGone(false, TransactionType.EXPENSE))
        assertFalse(HouseholdPublisher.originGone(false, TransactionType.CREDIT))
        listOf(TransactionType.INCOME, TransactionType.TRANSFER, TransactionType.INVESTMENT).forEach {
            assertTrue(HouseholdPublisher.originGone(false, it))
        }
        assertTrue(HouseholdPublisher.originGone(true, TransactionType.EXPENSE))
        assertTrue(HouseholdPublisher.originGone(null, null))
    }

    @Test
    fun `amounts go out in a form every receiver accepts`() {
        assertEquals("500", HouseholdPublisher.wireAmount(BigDecimal("500.00")))
        assertEquals("1200", HouseholdPublisher.wireAmount(BigDecimal("1.2E+3")))
        assertEquals("100", HouseholdPublisher.wireAmount(BigDecimal("99.9999999999")))
        assertEquals("0.12345679", HouseholdPublisher.wireAmount(BigDecimal("0.123456789")))
        val signed = EntryRecord("e", me, 1, false, HouseholdPublisher.wireAmount(BigDecimal("42.50")), "USD", occurredAt = now, sig = "AA")
        assertEquals("42.5", HouseholdApply.entry(null, signed, hh)?.amount?.toPlainString())
        assertNull(HouseholdApply.entry(null, signed.copy(amount = "42.50E0"), hh))
    }

    @Test
    fun `references and account numbers in a merchant don't leave the phone`() {
        assertEquals("POS XXXX Corner Market", HouseholdPublisher.wireMerchant("POS 400012 Corner Market"))
        assertEquals("UPI/XXXX/7 Eleven", HouseholdPublisher.wireMerchant("UPI/000000000001/7 Eleven"))
        assertEquals("Corner Market", HouseholdPublisher.wireMerchant("Corner Market"))
        assertEquals("Ref XXXX at Cafe 101", HouseholdPublisher.wireMerchant("Ref AB12CD34EF at Cafe 101"))
        assertEquals("Card XXXX XXXX", HouseholdPublisher.wireMerchant("Card 4000 0012"))
        assertEquals("Ref XXXX:XXXX Corner Market", HouseholdPublisher.wireMerchant("Ref 12:34 Corner Market"))
        assertEquals("Cafe 12:3", HouseholdPublisher.wireMerchant("Cafe 12:3"))
        assertEquals("Ref XXXX XXXX-XXXX Corner Market", HouseholdPublisher.wireMerchant("Ref 12 34-56 Corner Market"))
        assertEquals("Cafe 24 7", HouseholdPublisher.wireMerchant("Cafe 24 7"))
        assertEquals("Shop XXXX XXXX XXXX XXXX", HouseholdPublisher.wireMerchant("Shop 1234 5678 9012 34"))
        assertEquals("Cafe XXXX-XXXX", HouseholdPublisher.wireMerchant("Cafe 12-34"))
    }
}
