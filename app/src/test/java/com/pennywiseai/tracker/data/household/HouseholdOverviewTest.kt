package com.pennywiseai.tracker.data.household

import com.pennywiseai.tracker.data.database.entity.HouseholdBudgetEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEntryEntity
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.Money
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** "Ours left this month", per currency, from the household tables (synthetic data). */
class HouseholdOverviewTest {
    private val hh = "6a1c0f8e00004000800000000000000a"
    private val a = "00000000-0000-4000-8000-00000000000a"
    private val b = "00000000-0000-4000-8000-00000000000b"
    private val groceries = HouseholdCategories.uidFor("Groceries")
    private val dining = HouseholdCategories.uidFor("Dining")
    private val now = Instant.parse("2026-11-20T12:00:00Z").toEpochMilli()
    private val utc: ZoneId = ZoneOffset.UTC

    private fun entry(uid: String, amount: String, currency: String, category: String?, at: Long = now - 3_600_000, author: String = a, fingerprint: String? = null, tombstone: Boolean = false) =
        HouseholdEntryEntity(
            uid = uid, householdId = hh, authorMemberUid = author, revision = 1, tombstone = tombstone, amount = BigDecimal(amount), currency = currency,
            merchant = "Corner Market", householdCategoryUid = category, occurredAt = at, jointFingerprint = fingerprint
        )

    private fun budget(category: String, currency: String, amount: String) =
        HouseholdBudgetEntity(HouseholdCategories.budgetUid(category, currency), hh, category, currency, BigDecimal(amount), 1, a)

    @Test
    fun `what's left is per currency, never one blended figure`() {
        val entries = listOf(
            entry("e1", "500", "AED", groceries),
            entry("e2", "260", "AED", groceries, author = b),
            entry("e3", "1600", "INR", dining),
            entry("e4", "50", "AED", null),
            entry("e5", "999", "AED", groceries, at = Instant.parse("2026-10-31T12:00:00Z").toEpochMilli()), // last month
            entry("e6", "999", "AED", groceries, tombstone = true)
        )
        val month = HouseholdOverview.month(entries, listOf(budget(groceries, "AED", "2000"), budget(dining, "INR", "10000")), utc, now)

        assertEquals(mapOf("AED" to Money(BigDecimal("1240"), "AED"), "INR" to Money(BigDecimal("8400"), "INR")), month.left)
        assertEquals(mapOf("AED" to Money(BigDecimal("810"), "AED"), "INR" to Money(BigDecimal("1600"), "INR")), month.spent)
        val headline = CurrencyFormatter.formatByCurrency(month.left, maskIfHidden = false)
        assertTrue(headline, headline.contains("AED") && headline.contains("₹") && headline.contains(" · "))
        // Budgeted lines first; the unbudgeted one still shows what fed it.
        val line = month.lines.first { it.categoryUid == groceries }
        assertEquals(listOf("e1", "e2"), line.entries.map { it.uid }.sorted())
        assertNull(month.lines.last().budget)
        assertEquals(BigDecimal("50"), month.lines.last().spent)
    }

    @Test
    fun `a suggested duplicate isn't counted until someone settles it`() {
        val first = entry("d1", "120", "AED", groceries, fingerprint = "f00d")
        val second = entry("d2", "120", "AED", groceries, at = first.occurredAt + 600_000, author = b, fingerprint = "f00d")
        val month = HouseholdOverview.month(listOf(first, second), listOf(budget(groceries, "AED", "500")), utc, now)

        assertEquals(setOf("d2"), month.suggestedDuplicates)
        assertEquals(BigDecimal("380"), month.left.getValue("AED").amount)
        assertTrue(month.lines.single().entries.any { it.uid == "d2" })
        // Rejected (fingerprint cleared) or confirmed (the copy tombstoned): it counts once.
        val rejected = HouseholdOverview.month(listOf(first, second.copy(jointFingerprint = null)), emptyList(), utc, now)
        assertEquals(BigDecimal("240"), rejected.spent.getValue("AED").amount)
    }

    @Test
    fun `an over-budget month reads as short, not left`() {
        val month = HouseholdOverview.month(listOf(entry("o1", "1240", "AED", groceries)), listOf(budget(groceries, "AED", "1000")), utc, now)

        assertEquals(BigDecimal("-240"), month.left.getValue("AED").amount)
        val headline = CurrencyFormatter.formatByCurrency(month.left, maskIfHidden = false, keepSign = true)
        assertTrue(headline, headline.startsWith("-"))
    }

    @Test
    fun `my unsent entries aren't counted or listed until they go out`() {
        val entries = listOf(entry("u1", "100", "AED", groceries), entry("u2", "40", "AED", groceries))
        val month = HouseholdOverview.month(entries, listOf(budget(groceries, "AED", "500")), utc, now, unsent = setOf("u2"))

        assertEquals(BigDecimal("400"), month.left.getValue("AED").amount)
        assertEquals(listOf("u1"), month.lines.single().entries.map { it.uid })
    }

    @Test
    fun `months follow the household time zone`() {
        val lateOnTheLastDay = Instant.parse("2026-11-30T21:00:00Z").toEpochMilli() // 1 December in Dubai
        val inDecember = Instant.parse("2026-12-02T08:00:00Z").toEpochMilli()
        val e = listOf(entry("z1", "75", "AED", dining, at = lateOnTheLastDay))
        assertEquals(BigDecimal("75"), HouseholdOverview.month(e, emptyList(), ZoneId.of("Asia/Dubai"), inDecember).spent.getValue("AED").amount)
        assertTrue(HouseholdOverview.month(e, emptyList(), utc, inDecember).spent.isEmpty())
    }
}
