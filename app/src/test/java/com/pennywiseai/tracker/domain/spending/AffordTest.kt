package com.pennywiseai.tracker.domain.spending

import com.pennywiseai.tracker.data.database.entity.GoalContributionEntity
import com.pennywiseai.tracker.data.database.entity.GoalEntity
import com.pennywiseai.tracker.data.repository.GoalDetail
import com.pennywiseai.tracker.data.repository.GoalRules
import com.pennywiseai.tracker.domain.spending.Affordability.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

class AffordTest {
    private fun d(s: String) = BigDecimal(s)
    private fun safe(balance: String, bills: String = "0", budgetLeft: String? = null) =
        SafeToSpend("INR", d(balance), d(bills), days = 10, budgetLeft = budgetLeft?.let(::d))

    private val none = BigDecimal.ZERO

    @Test fun `a small price is a yes with what is left a day`() {
        val a = safe("12000", bills = "2000").afford(d("1000"), none)
        assertEquals(Verdict.YES, a.verdict)
        assertEquals(d("9000"), a.left)
        assertEquals(d("900"), a.perDay)
        assertNull(a.goalsMissed)
    }

    @Test fun `more than half of what is free is tight`() {
        assertEquals(Verdict.YES, safe("10000").afford(d("5000"), none).verdict)
        assertEquals(Verdict.TIGHT, safe("10000").afford(d("5001"), none).verdict)
        val all = safe("10000").afford(d("10000"), none)
        assertEquals(Verdict.TIGHT, all.verdict)
        assertNull(all.perDay)
    }

    @Test fun `bills the price would eat into make it a no`() {
        val a = safe("10000", bills = "8000").afford(d("3000"), none)
        assertEquals(Verdict.NO, a.verdict)
        assertEquals(d("1000"), a.short)
    }

    @Test fun `money there but the budget is not`() {
        val a = safe("50000", budgetLeft = "2000").afford(d("3000"), none)
        assertEquals(Verdict.OVER_BUDGET, a.verdict)
        assertEquals(d("-1000"), a.left)
        assertEquals(0, a.short.signum())
    }

    @Test fun `a goal left short makes it tight, against the balance and not the budget`() {
        val a = safe("10000").afford(d("3000"), d("8000"))
        assertEquals(Verdict.TIGHT, a.verdict)
        assertEquals(d("8000"), a.goalsMissed)
        assertNull(safe("50000", budgetLeft = "5000").afford(d("1000"), d("8000")).goalsMissed)
        // Can't pay for it at all: that's the answer, not the goal.
        assertNull(safe("1000").afford(d("3000"), d("8000")).goalsMissed)
    }

    private val start = LocalDate.of(2026, 12, 1)
    private val today = LocalDate.of(2026, 12, 20)

    private fun goal(target: String, due: LocalDate, vararg paid: Pair<LocalDate, String>, created: LocalDate = LocalDate.of(2026, 10, 1)): GoalDetail {
        val goal = GoalEntity(name = "Trip", targetAmount = d(target), dueDate = due, createdAt = created.atStartOfDay())
        val rows = paid.map { (date, amount) -> GoalContributionEntity(amount = d(amount), date = date) }
        return GoalDetail(GoalRules.progress(goal, rows, today), rows)
    }

    private fun needs(vararg goals: GoalDetail) = goalNeeds(goals.toList(), start, today).map { it.amount.toPlainString() }

    @Test fun `a goal needs its monthly share, less what went in this period`() {
        val due = LocalDate.of(2027, 4, 1)
        assertEquals(listOf("3000"), needs(goal("12000", due)))
        assertEquals(listOf("2000"), needs(goal("12000", due, today to "1000")))
        // Saved before this period: it lowers the share, it isn't this period's.
        assertEquals(listOf("2000"), needs(goal("12000", due, start.minusDays(1) to "4000")))
    }

    @Test fun `a goal given its share, reached or missed needs nothing`() {
        val due = LocalDate.of(2027, 4, 1)
        assertEquals(emptyList<String>(), needs(goal("12000", due, today to "3000")))
        assertEquals(emptyList<String>(), needs(goal("12000", due, today to "12000")))
        assertEquals(emptyList<String>(), needs(goal("12000", today.minusDays(1))))
    }

    @Test fun `a goal made mid period isn't asked for in full`() =
        assertEquals(listOf("6000"), needs(goal("12000", LocalDate.of(2027, 1, 20), created = today)))

    @Test fun `money taken back out raises the share, it isn't owed at once`() =
        assertEquals(listOf("3000"), needs(goal("12000", LocalDate.of(2027, 4, 1), start.minusDays(5) to "4000", today to "-4000")))

    @Test fun `a contribution dated ahead isn't put aside yet`() {
        val due = LocalDate.of(2027, 4, 1)
        assertEquals(listOf("3000"), needs(goal("12000", due, today.plusDays(3) to "3000")))
        assertEquals(listOf("3000"), needs(goal("12000", due, LocalDate.of(2027, 1, 5) to "12000")))
    }
}
