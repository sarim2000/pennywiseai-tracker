package com.pennywiseai.tracker.domain.review

import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionWithSplits
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth

class PeriodReviewTest {
    private var nextId = 1L

    private fun tx(
        date: String,
        amount: String = "100",
        type: TransactionType = TransactionType.EXPENSE,
        currency: String = "JOD",
        category: String = "Food",
        impact: BudgetImpactType? = null,
        excluded: Boolean = false,
    ) = TransactionWithSplits(
        TransactionEntity(
            id = nextId, amount = BigDecimal(amount), merchantName = "Shop", category = category,
            transactionType = type, dateTime = LocalDate.parse(date).atTime(12, 0), currency = currency,
            transactionHash = "h${nextId++}", budgetImpactType = impact, budgetCategory = category,
            excludedFromAnalytics = excluded,
        ),
        emptyList()
    )

    private fun range(kind: ReviewKind, offset: Int, today: String, cycle: Int = 1, week: DayOfWeek = DayOfWeek.SUNDAY) =
        reviewRange(kind, offset, LocalDate.parse(today), cycle, week)

    private fun review(
        range: ReviewRange,
        rows: List<TransactionWithSplits>,
        previous: List<TransactionWithSplits> = emptyList(),
        creditAsExpense: Boolean = false,
        loss: Map<String, BigDecimal> = emptyMap(),
    ) = runBlocking { buildPeriodReview(range, rows, previous, creditAsExpense, emptyMap(), loss) }

    // --- Ranges

    @Test
    fun `a recap's week can be found again after later weeks have ended`() {
        val week = range(ReviewKind.WEEK, -1, "2026-11-04")
        val threeWeeksOn = LocalDate.parse("2026-11-25")
        val offset = weekOffsetOf(week.start, threeWeeksOn, DayOfWeek.SUNDAY)
        assertEquals(-4, offset)
        assertEquals(week.start, reviewRange(ReviewKind.WEEK, offset, threeWeeksOn, 1, DayOfWeek.SUNDAY).start)
        // The week still running hasn't got a review; it falls back to the last full one.
        assertEquals(-1, weekOffsetOf(threeWeeksOn, threeWeeksOn, DayOfWeek.SUNDAY))
    }

    @Test
    fun `week is the last full one, starting on the local first day`() {
        val sunday = range(ReviewKind.WEEK, -1, "2026-11-04")
        assertEquals(LocalDate.parse("2026-10-25"), sunday.start)
        assertEquals(LocalDate.parse("2026-10-31"), sunday.end)
        assertEquals(LocalDate.parse("2026-10-18"), sunday.previousStart)
        assertEquals(LocalDate.parse("2026-10-24"), sunday.previousEnd)

        val monday = range(ReviewKind.WEEK, -1, "2026-11-04", week = DayOfWeek.MONDAY)
        assertEquals(LocalDate.parse("2026-10-26"), monday.start)
        assertEquals(LocalDate.parse("2026-11-01"), monday.end)
    }

    @Test
    fun `month follows the budget cycle, not the calendar`() {
        val cycle = range(ReviewKind.MONTH, -1, "2026-11-04", cycle = 25)
        assertEquals(LocalDate.parse("2026-09-25"), cycle.start)
        assertEquals(LocalDate.parse("2026-10-24"), cycle.end)
        assertEquals(LocalDate.parse("2026-08-25"), cycle.previousStart)
        assertEquals(LocalDate.parse("2026-09-24"), cycle.previousEnd)
    }

    @Test
    fun `the running year compares with the same span last year`() {
        val running = range(ReviewKind.YEAR, 0, "2026-11-04")
        assertFalse(running.isComplete)
        assertEquals(LocalDate.parse("2026-11-04"), running.end)
        assertEquals(LocalDate.parse("2025-11-04"), running.previousEnd)

        val finished = range(ReviewKind.YEAR, -1, "2026-11-04")
        assertTrue(finished.isComplete)
        assertEquals(LocalDate.parse("2025-12-31"), finished.end)
    }

    @Test
    fun `january opens on the year that ended, other months on the running one`() {
        assertEquals(-1, defaultReviewOffset(ReviewKind.YEAR, LocalDate.parse("2027-01-11")))
        assertEquals(0, defaultReviewOffset(ReviewKind.YEAR, LocalDate.parse("2026-12-15")))
        assertEquals(-1, defaultReviewOffset(ReviewKind.MONTH, LocalDate.parse("2027-01-11")))
    }

    // --- Money

    @Test
    fun `currencies are reviewed apart, never summed`() {
        val r = review(
            range(ReviewKind.MONTH, -1, "2026-11-04"),
            listOf(tx("2026-10-02", "500"), tx("2026-10-03", "10", currency = "USD"), tx("2026-10-04", "20")),
        )
        assertEquals(setOf("JOD", "USD"), r.currencies.map { it.currency }.toSet())
        assertEquals(BigDecimal("520"), r.currencies.first { it.currency == "JOD" }.spent)
        assertEquals(BigDecimal("10"), r.currencies.first { it.currency == "USD" }.spent)
        // Ordered by activity, not amount.
        assertEquals("JOD", r.currencies.first().currency)
    }

    @Test
    fun `refunds come off spend and aren't income, exclusions drop out`() {
        val r = review(
            range(ReviewKind.MONTH, -1, "2026-11-04"),
            listOf(
                tx("2026-10-02", "300"),
                tx("2026-10-03", "50", type = TransactionType.INCOME, impact = BudgetImpactType.DEDUCT_SPENT),
                tx("2026-10-04", "999", excluded = true),
                tx("2026-10-05", "1000", type = TransactionType.INCOME),
                tx("2026-10-06", "70", type = TransactionType.TRANSFER),
            ),
        ).currencies.single()
        assertEquals(BigDecimal("250"), r.spent)
        assertEquals(BigDecimal("1000"), r.income)
        // Every counted row: the expense, refund, income and transfer, not the excluded one.
        assertEquals(4, r.transactionCount)
        assertEquals(BigDecimal("250"), r.categories.single().amount)
    }

    @Test
    fun `card spend follows the count-as-expense setting`() {
        val rows = listOf(tx("2026-10-02", "300"), tx("2026-10-03", "40", type = TransactionType.CREDIT))
        val r = range(ReviewKind.MONTH, -1, "2026-11-04")
        assertEquals(BigDecimal("300"), review(r, rows).currencies.single().spent)
        assertEquals(BigDecimal("340"), review(r, rows, creditAsExpense = true).currencies.single().spent)
    }

    @Test
    fun `a forgiven loan counts as spent, even with no rows in that currency`() {
        val r = review(
            range(ReviewKind.MONTH, -1, "2026-11-04"),
            listOf(tx("2026-10-02", "100")),
            loss = mapOf("JOD" to BigDecimal("25"), "USD" to BigDecimal("5")),
        )
        assertEquals(BigDecimal("125"), r.currencies.first { it.currency == "JOD" }.spent)
        assertEquals(BigDecimal("5"), r.currencies.first { it.currency == "USD" }.spent)
    }

    // --- Comparison

    @Test
    fun `comparison needs a previous period the data really reaches back to`() {
        val cycle = range(ReviewKind.MONTH, -1, "2026-11-04")
        val rows = listOf(tx("2026-10-02", "120"))
        val covered = review(cycle, rows, listOf(tx("2026-09-02", "100"))).currencies.single()
        assertEquals(BigDecimal("100"), covered.previousSpent)
        assertEquals(20, percentChange(covered.spent, covered.previousSpent))
        // First row three weeks into September: tracking began mid-period.
        assertNull(review(cycle, rows, listOf(tx("2026-09-22", "100"))).currencies.single().previousSpent)
        assertNull(review(cycle, rows).currencies.single().previousSpent)
    }

    @Test
    fun `a sparse week still compares`() {
        val week = range(ReviewKind.WEEK, -1, "2026-11-04")
        val r = review(week, listOf(tx("2026-10-26", "50")), listOf(tx("2026-10-23", "100"))).currencies.single()
        assertEquals(-50, percentChange(r.spent, r.previousSpent))
    }

    @Test
    fun `a fully refunded period still shows`() {
        val r = review(
            range(ReviewKind.MONTH, -1, "2026-11-04"),
            listOf(
                tx("2026-10-02", "100"),
                tx("2026-10-03", "120", type = TransactionType.INCOME, impact = BudgetImpactType.DEDUCT_SPENT),
            ),
        ).currencies.single()
        assertEquals(BigDecimal.ZERO, r.spent)
        assertTrue(r.hasActivity)
    }

    @Test
    fun `a currency that stopped shows its fall to zero, without counting as activity`() {
        val r = review(
            range(ReviewKind.WEEK, -1, "2026-11-04"),
            listOf(tx("2026-10-26", "50")),
            listOf(tx("2026-10-23", "100", currency = "USD")),
        )
        val usd = r.currencies.first { it.currency == "USD" }
        assertEquals(BigDecimal.ZERO, usd.spent)
        assertEquals(BigDecimal("100"), usd.previousSpent)
        assertEquals(-100, percentChange(usd.spent, usd.previousSpent))
        assertFalse(usd.hasActivity)
        assertTrue(r.currencies.first { it.currency == "JOD" }.hasActivity)
    }

    @Test
    fun `no percent against nothing`() {
        assertNull(percentChange(BigDecimal("10"), null))
        assertNull(percentChange(BigDecimal("10"), BigDecimal.ZERO))
        assertEquals(0, percentChange(BigDecimal("100"), BigDecimal("100")))
    }

    @Test
    fun `a cycle lists what moved most, a year where it went`() {
        val rows = listOf(tx("2026-10-02", "500", category = "Rent"), tx("2026-10-03", "90", category = "Fun"))
        val previous = listOf(tx("2026-09-02", "500", category = "Rent"), tx("2026-09-03", "10", category = "Fun"), tx("2026-09-04", "40", category = "Gym"))
        val cycle = review(range(ReviewKind.MONTH, -1, "2026-11-04"), rows, previous).currencies.single()
        assertEquals(listOf("Fun", "Gym", "Rent"), cycle.categories.map { it.name })
        // A category that stopped still shows, as a drop to zero.
        assertEquals(BigDecimal.ZERO, cycle.categories[1].amount)

        val year = review(
            range(ReviewKind.YEAR, -1, "2026-11-04"),
            listOf(tx("2025-03-02", "500", category = "Rent"), tx("2025-04-03", "90", category = "Fun")),
        ).currencies.single()
        assertEquals(listOf("Rent", "Fun"), year.categories.map { it.name })
    }

    @Test
    fun `every category is kept, the screen's five first`() {
        val rows = (1..7).map { tx("2026-10-0$it", "${it * 10}", category = "C$it") }
        val cycle = review(range(ReviewKind.MONTH, -1, "2026-11-04"), rows).currencies.single()
        assertEquals(7, cycle.categories.size)
        assertEquals(listOf("C7", "C6", "C5", "C4", "C3"), cycle.categories.take(REVIEW_CATEGORY_LINES).map { it.name })
    }

    @Test
    fun `merchants are per currency, net of their refunds, largest first`() {
        fun at(merchant: String, row: TransactionWithSplits) = row.copy(transaction = row.transaction.copy(merchantName = merchant))
        val rows = listOf(
            at("Cafe", tx("2026-10-02", "30")),
            at("Cafe", tx("2026-10-03", "20")),
            at("Books", tx("2026-10-04", "80")),
            // Half of Books comes back, so Cafe leads.
            at("Books", tx("2026-10-05", "40", type = TransactionType.INCOME, impact = BudgetImpactType.DEDUCT_SPENT)),
            at("Gift", tx("2026-10-06", "10", type = TransactionType.INCOME)),
            at("Hidden", tx("2026-10-07", "999", excluded = true)),
            at("Cafe", tx("2026-10-08", "7", currency = "USD")),
        )
        val r = review(range(ReviewKind.MONTH, -1, "2026-11-04"), rows)
        val jod = r.currencies.first { it.currency == "JOD" }
        assertEquals(listOf(MerchantLine("Cafe", BigDecimal("50")), MerchantLine("Books", BigDecimal("40"))), jod.merchants)
        assertEquals(listOf(MerchantLine("Cafe", BigDecimal("7"))), r.currencies.first { it.currency == "USD" }.merchants)
    }

    @Test
    fun `a merchant refunded in full drops out, and the list stops at ten`() {
        fun at(merchant: String, row: TransactionWithSplits) = row.copy(transaction = row.transaction.copy(merchantName = merchant))
        val rows = (1..12).map { at("M$it", tx("2026-10-0${it % 9 + 1}", "${it * 10}")) } + listOf(
            at("M12", tx("2026-10-09", "120", type = TransactionType.INCOME, impact = BudgetImpactType.DEDUCT_SPENT)),
        )
        val merchants = review(range(ReviewKind.MONTH, -1, "2026-11-04"), rows).currencies.single().merchants
        assertEquals(10, merchants.size)
        assertEquals("M11", merchants.first().name)
        assertFalse(merchants.any { it.name == "M12" })
    }

    @Test
    fun `merchant names built from account digits stay out, and ten names still show`() {
        assertTrue(looksLikeAccountLabel("UPI Transfer to A/C XX1234"))
        assertTrue(looksLikeAccountLabel("UPI Transfer to 001234567890"))
        assertTrue(looksLikeAccountLabel("Card **42"))
        assertFalse(looksLikeAccountLabel("Swiggy"))
        assertFalse(looksLikeAccountLabel("7-Eleven"))
        assertFalse(looksLikeAccountLabel("Coffee 24"))

        fun at(merchant: String, row: TransactionWithSplits) = row.copy(transaction = row.transaction.copy(merchantName = merchant))
        // The biggest spend went to an account label; the ten named merchants after it all show.
        val rows = (1..10).map { at("M$it", tx("2026-10-0${it % 9 + 1}", "${it * 10}")) } +
            at("A/c XX1234", tx("2026-10-09", "500"))
        val merchants = review(range(ReviewKind.MONTH, -1, "2026-11-04"), rows).currencies.single().merchants
        assertEquals((10 downTo 1).map { "M$it" }, merchants.map { it.name })
    }

    @Test
    fun `a year has every month, net of that month's refunds`() {
        val year = review(
            range(ReviewKind.YEAR, -1, "2026-11-04"),
            listOf(
                tx("2025-03-02", "500"),
                tx("2025-03-20", "100", type = TransactionType.INCOME, impact = BudgetImpactType.DEDUCT_SPENT),
                tx("2025-07-02", "40"),
            ),
        ).currencies.single()
        assertEquals(12, year.months.size)
        assertEquals(BigDecimal("400"), year.months.first { it.month == YearMonth.of(2025, 3) }.spent)
        assertEquals(BigDecimal("40"), year.months.first { it.month == YearMonth.of(2025, 7) }.spent)
        assertEquals(BigDecimal.ZERO, year.months.first { it.month == YearMonth.of(2025, 1) }.spent)
        // Nothing tracked before March or after July; an empty month between them is a real zero.
        assertEquals((3..7).toList(), year.months.filter { it.recorded }.map { it.month.monthValue })
    }

    @Test
    fun `only a year says when its data actually starts`() {
        val full = partialYearSpan(LocalDate.parse("2026-01-05"), LocalDate.parse("2026-12-20"))
        assertNull(full)
        assertEquals(
            YearMonth.of(2026, 3) to YearMonth.of(2026, 11),
            partialYearSpan(LocalDate.parse("2026-03-05"), LocalDate.parse("2026-11-04")),
        )
        assertNull(partialYearSpan(null, null))
    }

    // --- Home banner

    private fun prompt(
        today: String,
        handledYear: String? = null,
        handledMonth: String? = null,
        cycle: Int = 1,
        count: (LocalDate, LocalDate) -> Int = { _, _ -> MIN_ROWS_FOR_REVIEW_PROMPT },
    ) = runBlocking {
        reviewPromptFor(LocalDate.parse(today), cycle, handledYear, handledMonth) { s, e -> count(s, e) }
    }

    @Test
    fun `january offers the year until it's handled, then the month`() {
        val year = prompt("2027-01-05")!!
        assertEquals(ReviewKind.YEAR, year.kind)
        assertEquals("2026", year.key)
        assertEquals(LocalDate.parse("2026-12-31"), year.end)

        assertEquals(ReviewKind.MONTH, prompt("2027-01-05", handledYear = "2026")!!.kind)
        assertNull(prompt("2027-01-05", handledYear = "2026", handledMonth = "2026-12"))
    }

    @Test
    fun `the last week of december already offers the year, once`() {
        val year = prompt("2026-12-26")!!
        assertEquals(ReviewKind.YEAR, year.kind)
        assertEquals("2026", year.key)
        assertEquals(LocalDate.parse("2026-01-01"), year.start)
        assertEquals(LocalDate.parse("2026-12-26"), year.end)

        assertEquals(ReviewKind.MONTH, prompt("2026-12-25")!!.kind)
        assertEquals(ReviewKind.MONTH, prompt("2026-12-31", handledYear = "2026")!!.kind)
        assertEquals(ReviewKind.MONTH, prompt("2027-01-01", handledYear = "2026")!!.kind)
    }

    @Test
    fun `the rest of the year offers the finished cycle, under a key old installs recognise`() {
        val p = prompt("2026-11-04")!!
        assertEquals(ReviewKind.MONTH, p.kind)
        assertEquals("2026-10", p.key)
        assertNull(prompt("2026-11-04", handledMonth = "2026-10"))
        // A non-calendar cycle still keys on the month it ended in.
        assertEquals("2026-10", prompt("2026-11-04", cycle = 25)!!.key)
        assertEquals(LocalDate.parse("2026-09-25"), prompt("2026-11-04", cycle = 25)!!.start)
    }

    @Test
    fun `a thin period earns no banner`() {
        assertNull(prompt("2026-11-04", count = { _, _ -> MIN_ROWS_FOR_REVIEW_PROMPT - 1 }))
        // A thin year in January falls through to the month rather than to nothing.
        val p = prompt("2027-01-05", count = { start, _ -> if (start.monthValue == 12) 30 else 3 })!!
        assertEquals(ReviewKind.MONTH, p.kind)
    }

    // --- Top categories

    @Test
    fun `top categories rank by amount even when the list ranks by change`() {
        val cycle = range(ReviewKind.MONTH, -1, "2026-11-04")
        // Rent is the biggest and never moves, so "what changed" leaves it out of first place.
        val current = listOf("Rent" to "900", "Food" to "300", "Fuel" to "50").map { (c, a) -> tx("2026-10-10", a, category = c) }
        val previous = listOf("Rent" to "900", "Food" to "100", "Fuel" to "200").map { (c, a) -> tx("2026-09-02", a, category = c) }
        val jod = review(cycle, current, previous).currencies.single()
        assertEquals("Food", jod.categories.first().name)
        assertEquals(listOf("Rent", "Food", "Fuel"), jod.topCategories.map { it.name })
    }

    @Test
    fun `a year's changes include a category that fell to nothing`() {
        val year = range(ReviewKind.YEAR, -1, "2026-11-04")
        // Travel was the biggest move but is gone this year, so the screen's list by amount drops it.
        val current = listOf("Rent", "Food", "Fuel", "Gifts", "Health", "Books").mapIndexed { i, c ->
            tx("2025-06-10", (900 - i * 100).toString(), category = c)
        }
        val previous = listOf("Rent" to "900", "Food" to "800", "Travel" to "5000").map { (c, a) -> tx("2024-01-05", a, category = c) }
        val jod = review(year, current, previous).currencies.single()
        assertTrue(jod.categories.take(REVIEW_CATEGORY_LINES).none { it.name == "Travel" })
        assertEquals("Travel", jod.changes.first().name)
    }
}
