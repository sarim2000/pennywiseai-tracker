package com.pennywiseai.tracker.data.household

import com.pennywiseai.parser.core.bank.BankParserFactory
import com.pennywiseai.tracker.data.database.entity.HouseholdEntryEntity
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The joint-account fixture (synthetic SMS, parsed by the real parsers): the same
 * SMS on both phones minutes apart, two wordings of one debit, two genuine
 * identical purchases by one member, a missing SMS, and two genuine identical purchases
 * on one joint card, one by each member. Every entry is kept; the first two cases and
 * the last come back as suggested duplicates for a person to confirm or dismiss.
 */
class JointFingerprintTest {
    private val hh = "6a1c0f8e-0000-4000-8000-000000000003"
    private val key = JointFingerprint.key(HouseholdCrypto.randomBytes(32), hh)
    private val a = SimulatedPhone(hh, "00000000-0000-4000-8000-00000000000a")
    private val b = SimulatedPhone(hh, "00000000-0000-4000-8000-00000000000b")
    private val t0 = 1_780_000_000_000
    private val minute = 60_000L
    private val sender = "AX-HDFCBK-S"

    private fun upiDebit(amount: String) = "Rs.$amount debited from A/c XX1234 on 20-Oct-25 to grocer@upi (UPI Ref No 000000000001)"
    private fun upiSent(amount: String) = "Sent Rs.$amount From HDFC Bank A/C *1234 To GROCER On 20/10/25 Ref 000000000001 Not You? Call 0000000000/SMS BLOCK UPI to 0000000000"
    private fun cardSpend(card: String) = "Spent Rs.250.00 On HDFC Bank Card $card At ..CAFE BREW On 2026-11-22:08:26:20.Not You? To Block+Reissue Call 0000000000/SMS BLOCK CC $card to 0000000000"

    /** What each phone publishes for one SMS it received: the parsed fields, fingerprinted. */
    private fun SimulatedPhone.publishes(id: Int, sms: String, at: Long): HouseholdEntryEntity {
        val parsed = BankParserFactory.parse(sms, sender, at)!!
        val fingerprint = JointFingerprint.of(key, parsed.bankName, parsed.accountLast4!!, parsed.amount, parsed.currency, parsed.type.name)
        val record = EntryRecord(
            "e0000000-0000-4000-8000-%012d".format(id), uid, 1, false, parsed.amount.toPlainString(), parsed.currency,
            parsed.merchant.orEmpty(), occurredAt = parsed.timestamp, fingerprint = fingerprint
        ).signed(hh, keys)
        return HouseholdApply.entry(null, record, hh)!!
    }

    @Test
    fun `joint-account fixture suggests only real duplicates and merges nothing`() {
        val entries = listOf(
            // 1. One SMS on both phones, minutes apart.
            a.publishes(1, upiDebit("500.00"), t0),
            b.publishes(2, upiDebit("500.00"), t0 + 4 * minute),
            // 2. Two wordings of one debit, with the amount written two ways.
            a.publishes(3, upiDebit("1200.00"), t0 + 180 * minute),
            b.publishes(4, upiSent("1200"), t0 + 182 * minute),
            // 3. Two genuine identical coffees on A's card, and the same coffee on B's own card.
            a.publishes(5, cardSpend("5678"), t0 + 360 * minute),
            a.publishes(6, cardSpend("5678"), t0 + 370 * minute),
            b.publishes(7, cardSpend("9012"), t0 + 361 * minute),
            // 4. A debit whose SMS reached only A.
            a.publishes(8, upiDebit("75.00"), t0 + 540 * minute),
            // 5. Two genuine identical coffees on one joint card, one by each member, minutes apart. Indistinguishable
            // from case 1, so it is only suggested; a person dismisses it and both entries stay.
            a.publishes(10, cardSpend("3456"), t0 + 720 * minute),
            b.publishes(11, cardSpend("3456"), t0 + 725 * minute)
        )

        assertEquals(10, entries.map { it.uid }.distinct().size)
        assertEquals(
            listOf(entries[0].uid to entries[1].uid, entries[2].uid to entries[3].uid, entries[8].uid to entries[9].uid),
            JointFingerprint.suggestedDuplicates(entries)
        )
        // Outside the window the same debit is not suggested.
        val later = b.publishes(9, upiDebit("500.00"), t0 + 2 * JointFingerprint.WINDOW_MS)
        assertEquals(emptyList<Pair<String, String>>(), JointFingerprint.suggestedDuplicates(listOf(entries[0], later)))
    }
    @Test
    fun `one matching report cannot suppress two purchases`() {
        val first = a.publishes(1, upiDebit("500.00"), t0).copy(occurredAt = t0)
        val report = b.publishes(2, upiDebit("500.00"), t0).copy(occurredAt = t0 + minute)
        val second = a.publishes(3, upiDebit("500.00"), t0).copy(occurredAt = t0 + 30 * minute)

        assertEquals(
            listOf(first.uid to report.uid),
            JointFingerprint.suggestedDuplicates(listOf(second, report, first))
        )
    }
}
