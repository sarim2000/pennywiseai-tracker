package com.pennywiseai.tracker.data.household

import com.pennywiseai.tracker.data.database.entity.HouseholdEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipLogEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Full catch-up and the mailbox framing (docs/household-protocol.md, "Catch-up"). Synthetic data only. */
class HouseholdCatchupTest {
    private val hh = "6a1c0f8e00004000800000000000000b"
    private val t = 1_780_000_000_000
    private val a = SimulatedPhone(hh, "00000000-0000-4000-8000-00000000000a")
    private val b = SimulatedPhone(hh, "00000000-0000-4000-8000-00000000000b")

    private fun household() = HouseholdEntity(id = hh, name = "", myMemberUid = a.uid, epoch = 1, timeZone = "UTC", createdAt = t)

    @Test
    fun `a phone that missed batches converges from one snapshot`() {
        val genesis = SimulatedPhone.genesis(a, b, t)
        a.receive(genesis)
        b.receive(genesis)
        val batches = listOf(
            a.publish(a.entry("e0000000-0000-4000-8000-000000000001", 1, "42.5", "USD", "Corner Market")),
            a.publish(a.entry("e0000000-0000-4000-8000-000000000001", 2, "45", "USD", "Corner Market")),
            a.publish(a.entry("e0000000-0000-4000-8000-000000000002", 1, "30", "AED", "Fuel Stop", tombstone = true)),
            b.publish(b.entry("e0000000-0000-4000-8000-000000000003", 1, "3", "GBP", "Tea Room"))
        )
        batches.forEach { a.receive(it) }
        // B never saw A's batches (they expired), only its own entry.
        b.receive(batches[3])
        val request = b.publish(CatchupRequest("r1"))
        val asked = (receiveEnvelope(request, a.state, a::epochKey) as Received.Records).records.single() as CatchupRequest

        val records = HouseholdSnapshot.records(b.uid, true, household(), emptyList(), a.entries.values.toList(), emptyList(), held = emptySet())
        val parts = HouseholdSnapshot.parts(asked.requestId, b.uid, records)
        parts.forEach { b.receive(a.publish(it)) }

        assertEquals(a.view(), b.view())
        assertEquals(Pair<String?, Boolean>(null, true), HouseholdSnapshot.advance(null, parts.single()))
    }

    @Test
    fun `a relayed record that its writer didn't sign is rejected`() {
        val genesis = SimulatedPhone.genesis(a, b, t)
        a.receive(genesis)
        b.receive(genesis)
        val real = b.entry("e0000000-0000-4000-8000-000000000003", 1, "3", "GBP", "Tea Room")
        val forged = real.copy(amount = "300")
        b.receive(a.publish(SnapshotPart("r1", "s1", b.uid, 0, 1, listOf(forged))))
        assertEquals(listOf("bad snapshot record signature"), b.rejected)
        assertTrue(b.entries.isEmpty())
    }

    @Test
    fun `my held entries stay out, and later members get only household records and their own`() {
        val signed = a.entry("e0000000-0000-4000-8000-000000000001", 1, "42.5", "USD", "Corner Market")
        val mine = HouseholdApply.entry(null, signed, hh)!!
        val theirs = HouseholdApply.entry(null, b.entry("e0000000-0000-4000-8000-000000000002", 1, "3", "GBP", "Tea Room"), hh)!!
        val unsent = mine.copy(uid = "e0000000-0000-4000-8000-000000000009", revision = 0, signature = null)
        val all = listOf(mine, theirs, unsent)
        assertEquals(2, HouseholdSnapshot.records("c", true, household(), emptyList(), all, emptyList(), held = emptySet()).size)
        assertEquals(listOf(theirs.uid), HouseholdSnapshot.records("c", true, household(), emptyList(), all, emptyList(), held = setOf(mine.uid)).map { (it as EntryRecord).uid })
        val draft = mine.copy(merchant = "Held edit", signature = null, releasedRecord = RecordsJson.encode(listOf(mine.toRecord())).toString(Charsets.UTF_8))
        val catchup = HouseholdSnapshot.records("c", true, household(), emptyList(), listOf(draft), emptyList(), held = setOf(mine.uid))
        assertEquals(mine.toRecord(), catchup.single())
        assertEquals(listOf(theirs.uid), HouseholdSnapshot.records(b.uid, false, household(), emptyList(), all, emptyList(), emptySet()).map { (it as EntryRecord).uid })
    }

    @Test
    fun `full scope comes from the log`() {
        fun row(seq: Long, kind: HouseholdMembershipKind, subject: String) =
            HouseholdMembershipLogEntity("h$seq", hh, seq, null, kind, subject, 1, ByteArray(0), ByteArray(0))
        val log = listOf(
            row(0, HouseholdMembershipKind.CREATE, "a"), row(1, HouseholdMembershipKind.ADD, "b"), row(2, HouseholdMembershipKind.EPOCH, ""),
            row(3, HouseholdMembershipKind.ADD, "b2"), row(4, HouseholdMembershipKind.REPLACE, "b"), row(5, HouseholdMembershipKind.EPOCH, ""),
            row(6, HouseholdMembershipKind.ADD, "c"), row(7, HouseholdMembershipKind.EPOCH, "")
        )
        assertTrue(HouseholdSnapshot.fullScope(log, "a"))
        assertTrue(HouseholdSnapshot.fullScope(log, "b2"))
        assertFalse(HouseholdSnapshot.fullScope(log, "c"))
    }

    @Test
    fun `a snapshot completes only when its parts arrive in order`() {
        fun part(id: String, n: Int) = SnapshotPart("r", id, "b", n, 3, emptyList())
        var progress: String? = null
        progress = HouseholdSnapshot.advance(progress, part("s1", 0))!!.first
        assertEquals("s1:3:1", progress)
        assertNull(HouseholdSnapshot.advance(progress, part("s2", 2)))
        assertNull(HouseholdSnapshot.advance(progress, part("s1", 1).copy(of = 2)))
        assertNull(HouseholdSnapshot.advance(progress, part("s3", 0).copy(of = 0)))
        progress = HouseholdSnapshot.advance(progress, part("s1", 1))!!.first
        assertEquals(null to true, HouseholdSnapshot.advance(progress, part("s1", 2)))
    }

    @Test
    fun `batches go up padded to a mailbox bucket`() {
        val small = ByteArray(10) { 7 }
        assertEquals(1024, MailboxFrame.pad(small).size)
        assertEquals(4096, MailboxFrame.pad(ByteArray(1021)).size)
        assertTrue(small.contentEquals(MailboxFrame.unpad(MailboxFrame.pad(small))))
        assertEquals(
            "pennywise-household-register-v1\nh\nc\naa 11\nbb 22",
            String(HouseholdMailbox.roster("h", "c", listOf("bb" to "22", "aa" to "11")))
        )
        assertNull(HouseholdMailbox.normalizeUrl("http://10.0.2.2:8787", allowHttp = false))
        assertEquals("http://10.0.2.2:8787", HouseholdMailbox.normalizeUrl("http://10.0.2.2:8787/", allowHttp = true))
    }
}
