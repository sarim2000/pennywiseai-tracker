package com.pennywiseai.tracker.data.household

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Household budgets: one line per category and currency, the latest edit wins on every phone (synthetic data). */
class HouseholdBudgetTest {
    private val hh = "6a1c0f8e00004000800000000000000a"
    private val a = "00000000-0000-4000-8000-00000000000a"
    private val b = "00000000-0000-4000-8000-00000000000b"
    private val keysA = SoftwareKeys()
    private val keysB = SoftwareKeys()
    private val groceries = HouseholdCategories.uidFor("Groceries")
    private val uid = HouseholdCategories.budgetUid(groceries, "AED")

    private fun record(amount: String, lamport: Long, editor: String, keys: HouseholdDeviceKeys) =
        BudgetRecord(uid, groceries, "AED", amount, lamport, editor).signed(hh, keys)

    @Test
    fun `two phones setting one line converge on the same row`() {
        val fromA = record("2000", 3, a, keysA)
        val fromB = record("1800", 3, b, keysB)
        val aFirst = HouseholdApply.budget(HouseholdApply.budget(null, fromA, hh), fromB, hh) ?: HouseholdApply.budget(null, fromA, hh)
        val bFirst = HouseholdApply.budget(HouseholdApply.budget(null, fromB, hh), fromA, hh) ?: HouseholdApply.budget(null, fromB, hh)
        assertEquals(aFirst!!.editedByMemberUid, bFirst!!.editedByMemberUid)
        assertEquals(aFirst.amount, bFirst.amount)
        // A later edit wins whoever made it; an older one is ignored.
        val later = HouseholdApply.budget(aFirst, record("2500", 4, a, keysA), hh)!!
        assertEquals("2500", later.amount.toPlainString())
        assertNull(HouseholdApply.budget(later, record("100", 2, b, keysB), hh))
    }

    @Test
    fun `a rival row for one line, a negative or malformed limit is ignored`() {
        assertNull(HouseholdApply.budget(null, record("2000", 1, a, keysA).copy(uid = "00000000-0000-4000-8000-0000000000ff"), hh))
        assertNull(HouseholdApply.budget(null, record("-5", 1, a, keysA), hh))
        assertNull(HouseholdApply.budget(null, record("2e3", 1, a, keysA), hh))
        assertNull(HouseholdApply.budget(null, BudgetRecord(uid, groceries, "aed", "1", 1, a).signed(hh, keysA), hh))
    }

    @Test
    fun `budgets travel in a records batch and are signed over their fields`() {
        val r = record("2000", 1, a, keysA)
        assertEquals(listOf(r), RecordsJson.decode(RecordsJson.encode(listOf(r))))
        val b1 = HouseholdApply.budget(null, r, hh)!!
        assertEquals(r, b1.toRecord())
    }
}
