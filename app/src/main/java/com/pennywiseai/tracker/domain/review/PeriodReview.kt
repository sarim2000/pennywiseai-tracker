package com.pennywiseai.tracker.domain.review

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionWithSplits
import com.pennywiseai.tracker.data.ledger.forTotals
import com.pennywiseai.tracker.domain.model.BudgetCycle
import com.pennywiseai.tracker.domain.model.TransactionTypeFilter
import com.pennywiseai.tracker.domain.spending.RecurringCharge
import com.pennywiseai.tracker.domain.spending.analyticsRowsFor
import com.pennywiseai.tracker.domain.spending.defaultTypeFilter
import com.pennywiseai.tracker.domain.spending.netOf
import com.pennywiseai.tracker.domain.spending.refundNetting
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/** The three reviews are one calculation over a different range. */
enum class ReviewKind {
    WEEK,
    MONTH,
    YEAR;

    companion object {
        fun fromName(value: String?): ReviewKind = entries.firstOrNull { it.name == value } ?: MONTH
    }
}

/** A period under review and the period it is compared with, both inclusive. */
data class ReviewRange(
    val kind: ReviewKind,
    val start: LocalDate,
    val end: LocalDate,
    val previousStart: LocalDate,
    val previousEnd: LocalDate,
    /** False for the year still running, whose comparison stops at the same date last year. */
    val isComplete: Boolean,
)

/** [offset] counts back from [today], the day it was chosen: a period can't turn into another while the screen waits. */
data class ReviewSelection(val kind: ReviewKind, val offset: Int, val today: LocalDate)

/** The newest period that can be reviewed: a week or cycle only once it has ended. */
internal fun latestReviewOffset(kind: ReviewKind): Int = if (kind == ReviewKind.YEAR) 0 else -1

/** In January the year worth opening is the one that just ended, not eleven days of the new one. */
internal fun defaultReviewOffset(kind: ReviewKind, today: LocalDate): Int =
    if (kind == ReviewKind.YEAR && today.monthValue == 1) -1 else latestReviewOffset(kind)

/** The [reviewRange] offset of the week holding [date], never newer than the last full week. */
internal fun weekOffsetOf(date: LocalDate, today: LocalDate, firstDayOfWeek: DayOfWeek): Int {
    val weekOf = TemporalAdjusters.previousOrSame(firstDayOfWeek)
    return ChronoUnit.WEEKS.between(today.with(weekOf), date.with(weekOf)).toInt()
        .coerceAtMost(latestReviewOffset(ReviewKind.WEEK))
}

/** [offset] counts back from the period containing [today], which is 0. */
internal fun reviewRange(
    kind: ReviewKind,
    offset: Int,
    today: LocalDate,
    cycleStartDay: Int,
    firstDayOfWeek: DayOfWeek,
): ReviewRange = when (kind) {
    ReviewKind.WEEK -> {
        val start = today.with(TemporalAdjusters.previousOrSame(firstDayOfWeek)).plusWeeks(offset.toLong())
        ReviewRange(kind, start, start.plusDays(6), start.minusWeeks(1), start.minusDays(1), isComplete = true)
    }
    ReviewKind.MONTH -> {
        var cycle = BudgetCycle.currentCycle(today, cycleStartDay)
        repeat(-offset) { cycle = BudgetCycle.previousCycle(cycle, cycleStartDay) }
        val previous = BudgetCycle.previousCycle(cycle, cycleStartDay)
        ReviewRange(kind, cycle.first, cycle.second, previous.first, previous.second, isComplete = true)
    }
    ReviewKind.YEAR -> {
        val year = today.year + offset
        if (offset == 0) {
            ReviewRange(
                kind, LocalDate.of(year, 1, 1), today,
                LocalDate.of(year - 1, 1, 1), today.minusYears(1), isComplete = false
            )
        } else {
            ReviewRange(
                kind, LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31),
                LocalDate.of(year - 1, 1, 1), LocalDate.of(year - 1, 12, 31), isComplete = true
            )
        }
    }
}

data class CategoryLine(val name: String, val amount: BigDecimal, val previous: BigDecimal?)

data class MonthPoint(
    val month: YearMonth,
    val spent: BigDecimal,
    /** False before the year's first row or after its last: nothing was tracked, which isn't a zero. */
    val recorded: Boolean = true,
)

/** Spent at one merchant, net of refunds that carry its name, as Analytics' merchant view. */
data class MerchantLine(val name: String, val amount: BigDecimal)

/** One currency's review. Amounts in different currencies never meet. */
data class CurrencyReview(
    val currency: String,
    val spent: BigDecimal,
    /** Null when the previous period can't be compared fairly. */
    val previousSpent: BigDecimal?,
    val income: BigDecimal,
    /** Every row that counts toward any total: spend, income, refunds and transfers alike. */
    val transactionCount: Int,
    /** Every category with spend in either period; the screen shows the first [REVIEW_CATEGORY_LINES]. */
    val categories: List<CategoryLine>,
    /**
     * The biggest categories by amount, whatever [categories] is sorted by: a week or
     * cycle lists what changed most, which can leave out the largest steady category.
     */
    val topCategories: List<CategoryLine> = emptyList(),
    /**
     * The categories that moved most since the previous period, biggest move first, for
     * every kind: a year's [categories] rank by amount, which can drop a category that
     * fell to nothing. Empty without a fair comparison.
     */
    val changes: List<CategoryLine> = emptyList(),
    /** Year only. Months are net of refunds; a forgiven loan counts in [spent] alone. */
    val months: List<MonthPoint>,
    /** The biggest [MERCHANT_LINES], largest first, leaving out names that carry account digits. */
    val merchants: List<MerchantLine> = emptyList(),
) {
    /** False for a currency shown only because it fell to nothing since the previous period. */
    val hasActivity: Boolean get() = transactionCount > 0 || spent.signum() > 0

    /**
     * Whether [categories] read as "what changed", each with its change: a week or a cycle
     * that compares fairly. A year reads as "where it went", without changes, on the
     * screen and in the PDF report alike.
     */
    fun showsCategoryChange(kind: ReviewKind): Boolean = kind != ReviewKind.YEAR && previousSpent != null
}

data class PeriodReview(
    val range: ReviewRange,
    val currencies: List<CurrencyReview>,
    /** The first and last transaction actually recorded in the range, for an honest coverage label. */
    val firstRecorded: LocalDate?,
    val lastRecorded: LocalDate?,
    /** Anything recorded before this period, so going further back can show something. */
    val hasOlder: Boolean,
    /** Only when asked for: the cycles leading up to this one and their rows. */
    val detail: PeriodDetail? = null,
)

/** One cycle in one currency, by the same definitions as [CurrencyReview]. */
data class CycleTotal(
    val start: LocalDate,
    val end: LocalDate,
    val income: BigDecimal,
    val spent: BigDecimal,
    /** Net of refunds, rolled up to parent categories. */
    val byCategory: Map<String, BigDecimal>,
) {
    val hasActivity: Boolean get() = income.signum() > 0 || spent.signum() > 0
}

/**
 * What a review doesn't keep: every cycle of the last few, oldest first and ending
 * with the reviewed one, and the spending rows behind them. Same scope as the review.
 */
data class PeriodDetail(
    /** Per currency, one entry for every cycle, zero when nothing was recorded in it. */
    val cycles: Map<String, List<CycleTotal>>,
    /** Rows that count as spending across those cycles, every currency: for medians and merchants. */
    val spendRows: List<TransactionWithSplits>,
    /**
     * Every charge across those cycles that could pay a bill ([RecurringCharge.SPEND_TYPES]),
     * at its full amount and whatever counts as spending: a card charge pays its
     * subscription even with card spending left out of expenses.
     */
    val paymentRows: List<TransactionEntity> = emptyList(),
    /** Card purchases across those cycles, every currency, with their splits: counted or not. */
    val cardRows: List<TransactionWithSplits> = emptyList(),
    /** The type view the cycles' spend is counted as, for a list of what a cycle spent. */
    val spendFilter: TransactionTypeFilter = TransactionTypeFilter.EXPENSE,
)

/** The [count] cycles ending with [range]'s, oldest first. */
internal fun cyclesEndingWith(range: ReviewRange, cycleStartDay: Int, count: Int): List<Pair<LocalDate, LocalDate>> =
    generateSequence(range.start to range.end) { BudgetCycle.previousCycle(it, cycleStartDay) }
        .take(count)
        .toList()
        .reversed()

/**
 * [rows] already scoped and covering every one of [cycles]. [settlementLoss] holds each
 * cycle's forgiven-loan loss, in the same order, which counts as spent as in the review.
 */
internal suspend fun buildPeriodDetail(
    cycles: List<Pair<LocalDate, LocalDate>>,
    rows: List<TransactionWithSplits>,
    creditAsExpense: Boolean,
    parentOf: Map<String, String>,
    settlementLoss: List<Map<String, BigDecimal>> = emptyList(),
): PeriodDetail {
    val filter = defaultTypeFilter(creditAsExpense)
    val byCurrency = rows.groupBy { it.transaction.currency }
    val currencies = byCurrency.keys + settlementLoss.flatMap { it.keys }
    val totals = currencies.associateWith { currency ->
        cycles.mapIndexed { index, (start, end) ->
            val inCycle = byCurrency[currency].orEmpty()
                .filter { it.transaction.dateTime.toLocalDate() in start..end }
            val spend = spendOf(inCycle, filter, parentOf)
            CycleTotal(
                start = start,
                end = end,
                income = analyticsRowsFor(inCycle, TransactionTypeFilter.INCOME)
                    .fold(BigDecimal.ZERO) { sum, row -> sum + row.transaction.amount },
                spent = spend.total + (settlementLoss.getOrNull(index)?.get(currency) ?: BigDecimal.ZERO),
                byCategory = spend.byCategory,
            )
        }
    }
    return PeriodDetail(
        cycles = totals,
        spendRows = analyticsRowsFor(rows, filter),
        paymentRows = rows.map { it.transaction }.filter { it.transactionType in RecurringCharge.SPEND_TYPES },
        cardRows = rows.filter { it.transaction.transactionType == TransactionType.CREDIT },
        spendFilter = filter,
    )
}

/** Whole-percent change, or null when there is nothing to compare against. */
internal fun percentChange(current: BigDecimal, previous: BigDecimal?): Int? {
    if (previous == null || previous.signum() <= 0) return null
    return (current - previous).multiply(BigDecimal(100))
        .divide(previous, 0, RoundingMode.HALF_UP).toInt()
}

/**
 * The months "2026" is really made of. A year with data from March isn't a year, so
 * the share card says "MAR – DEC 2026" rather than imply twelve months it doesn't have.
 * Null when the whole calendar year is covered.
 */
internal fun partialYearSpan(firstRecorded: LocalDate?, lastRecorded: LocalDate?): Pair<YearMonth, YearMonth>? {
    if (firstRecorded == null || lastRecorded == null) return null
    if (firstRecorded.monthValue == 1 && lastRecorded.monthValue == 12) return null
    return YearMonth.from(firstRecorded) to YearMonth.from(lastRecorded)
}

/**
 * Whether [rows] reach back far enough to compare against. Someone who started
 * tracking in late March shouldn't be told they spent 60% more than the year before.
 */
// ponytail: judged from the first row in the previous period; a sparse month can lose its comparison. Weeks are exempt because a week with a single row is normal.
private fun coversPrevious(range: ReviewRange, rows: List<TransactionWithSplits>): Boolean {
    val earliest = rows.minOfOrNull { it.transaction.dateTime.toLocalDate() } ?: return false
    if (range.kind == ReviewKind.WEEK) return true
    val days = ChronoUnit.DAYS.between(range.previousStart, range.previousEnd) + 1
    return !earliest.isAfter(range.previousStart.plusDays(days / 4))
}

private class Spend(
    val total: BigDecimal,
    val byCategory: Map<String, BigDecimal>,
    val byMonth: Map<YearMonth, BigDecimal>,
    val byMerchant: Map<String, BigDecimal> = emptyMap(),
)

/** Analytics' spend definition for one currency: refunds netted, loans and exclusions out. */
private suspend fun spendOf(
    rows: List<TransactionWithSplits>,
    filter: TransactionTypeFilter,
    parentOf: Map<String, String>,
): Spend {
    val counted = analyticsRowsFor(rows, filter)
    val refunds = refundNetting(rows, filter, null, parentOf) { it.amount }

    val categories = mutableMapOf<String, BigDecimal>()
    val months = mutableMapOf<YearMonth, BigDecimal>()
    val merchants = mutableMapOf<String, BigDecimal>()
    var gross = BigDecimal.ZERO
    for (row in counted) {
        gross += row.transaction.amount
        months.merge(YearMonth.from(row.transaction.dateTime), row.transaction.amount, BigDecimal::add)
        merchants.merge(row.transaction.merchantName, row.transaction.amount, BigDecimal::add)
        row.getAmountByCategory().forEach { (category, amount) ->
            categories.merge(category.ifEmpty { "Others" }.let { parentOf[it] ?: it }, amount, BigDecimal::add)
        }
    }
    val monthRefunds = mutableMapOf<YearMonth, BigDecimal>()
    refunds.byDay.forEach { (day, amount) -> monthRefunds.merge(YearMonth.from(day), amount, BigDecimal::add) }
    return Spend(
        total = netOf(gross, refunds.total),
        byCategory = categories.mapValues { (name, amount) -> netOf(amount, refunds.byCategory[name]) },
        byMonth = months.mapValues { (month, amount) -> netOf(amount, monthRefunds[month]) },
        byMerchant = merchants.mapValues { (name, amount) -> netOf(amount, refunds.byMerchant[name]) },
    )
}

/**
 * Builds the review from rows already scoped to the profile and without ignored
 * accounts. [settlementLoss] is money forgiven on lent loans in each range, which
 * Home counts as spent (#938) and no transaction row carries.
 */
internal suspend fun buildPeriodReview(
    range: ReviewRange,
    rows: List<TransactionWithSplits>,
    previousRows: List<TransactionWithSplits>,
    creditAsExpense: Boolean,
    parentOf: Map<String, String>,
    settlementLoss: Map<String, BigDecimal> = emptyMap(),
    previousSettlementLoss: Map<String, BigDecimal> = emptyMap(),
): PeriodReview {
    val filter = defaultTypeFilter(creditAsExpense)
    val comparable = coversPrevious(range, previousRows)
    val current = rows.groupBy { it.transaction.currency }
    val previous = previousRows.groupBy { it.transaction.currency }

    // A currency used last period and not this one is still news: it fell to nothing.
    val compared = if (comparable) previous.keys + previousSettlementLoss.keys else emptySet()
    val recorded = rows.map { it.transaction.dateTime.toLocalDate() }
    val firstRecorded = recorded.minOrNull()
    val lastRecorded = recorded.maxOrNull()
    val currencies = (current.keys + settlementLoss.keys + compared).map { currency ->
        val spend = spendOf(current[currency].orEmpty(), filter, parentOf)
        val before = previous[currency]?.takeIf { comparable }?.let { spendOf(it, filter, parentOf) }
            ?: Spend(BigDecimal.ZERO, emptyMap(), emptyMap()).takeIf { comparable && previousSettlementLoss[currency] != null }
        val income = analyticsRowsFor(current[currency].orEmpty(), TransactionTypeFilter.INCOME)
            .fold(BigDecimal.ZERO) { sum, row -> sum + row.transaction.amount }
        CurrencyReview(
            currency = currency,
            spent = spend.total + (settlementLoss[currency] ?: BigDecimal.ZERO),
            previousSpent = before?.let { it.total + (previousSettlementLoss[currency] ?: BigDecimal.ZERO) },
            income = income,
            transactionCount = current[currency].orEmpty().forTotals().size,
            categories = categoryLines(range, spend, before),
            topCategories = topCategoryLines(spend),
            changes = if (before == null) emptyList() else changedCategoryLines(spend, before),
            months = if (range.kind == ReviewKind.YEAR) monthPoints(range, spend, firstRecorded, lastRecorded) else emptyList(),
            merchants = spend.byMerchant
                .filter { (name, amount) -> amount.signum() > 0 && !looksLikeAccountLabel(name) }
                .map { (name, amount) -> MerchantLine(name, amount) }
                .sortedWith(compareByDescending<MerchantLine> { it.amount }.thenBy { it.name })
                .take(MERCHANT_LINES),
        )
    }
        .filter { it.hasActivity || (it.previousSpent?.signum() ?: 0) > 0 }
        // By activity, not by amount: 1,000 of one currency says nothing against 1,000 of another.
        .sortedWith(compareByDescending<CurrencyReview> { it.transactionCount }.thenBy { it.currency })

    return PeriodReview(
        range = range,
        currencies = currencies,
        firstRecorded = firstRecorded,
        lastRecorded = lastRecorded,
        hasOlder = previousRows.isNotEmpty(),
    )
}

/** A year reads as "where it went"; a week or cycle as "what changed", when that's known. */
private fun categoryLines(range: ReviewRange, spend: Spend, before: Spend?): List<CategoryLine> {
    if (before != null && range.kind != ReviewKind.YEAR) return byChange(comparedLines(spend, before))
    return comparedLines(spend, before).sortedByDescending { it.amount }
}

private fun changedCategoryLines(spend: Spend, before: Spend): List<CategoryLine> =
    byChange(comparedLines(spend, before)).take(REVIEW_CATEGORY_LINES)

private fun byChange(lines: List<CategoryLine>): List<CategoryLine> =
    lines.sortedByDescending { (it.amount - (it.previous ?: BigDecimal.ZERO)).abs() }

private fun comparedLines(spend: Spend, before: Spend?): List<CategoryLine> {
    val names = spend.byCategory.keys + before?.byCategory?.keys.orEmpty()
    return names.map { name ->
        CategoryLine(
            name = name,
            amount = spend.byCategory[name] ?: BigDecimal.ZERO,
            previous = before?.let { it.byCategory[name] ?: BigDecimal.ZERO },
        )
    }.filter { it.amount.signum() > 0 || (it.previous?.signum() ?: 0) > 0 }
}

private fun topCategoryLines(spend: Spend): List<CategoryLine> =
    spend.byCategory.filterValues { it.signum() > 0 }
        .map { (name, amount) -> CategoryLine(name, amount, previous = null) }
        .sortedWith(compareByDescending<CategoryLine> { it.amount }.thenBy { it.name })
        .take(REVIEW_CATEGORY_LINES)

private fun monthPoints(range: ReviewRange, spend: Spend, first: LocalDate?, last: LocalDate?): List<MonthPoint> =
    generateSequence(YearMonth.from(range.start)) { it.plusMonths(1) }
        .takeWhile { !it.isAfter(YearMonth.from(range.end)) }
        .map { month ->
            MonthPoint(
                month = month,
                spent = spend.byMonth[month] ?: BigDecimal.ZERO,
                recorded = first != null && last != null && month >= YearMonth.from(first) && month <= YearMonth.from(last),
            )
        }
        .toList()

/** The categories the Review screen and the share cards list; the PDF report lists them all. */
internal const val REVIEW_CATEGORY_LINES = 5

private const val MERCHANT_LINES = 10

/**
 * A merchant name that carries an account or phone number, such as a parser's
 * "UPI Transfer to A/C XX1234": kept out of the top merchants, which a PDF report
 * prints and which must carry no account numbers. Left out before the list is cut
 * to [MERCHANT_LINES], so it still holds ten names when there are ten.
 */
internal fun looksLikeAccountLabel(name: String): Boolean = ACCOUNT_DIGITS.containsMatchIn(name)

/** Four or more digits in a row, or masked digits such as `XX12` / `**12`. */
private val ACCOUNT_DIGITS = Regex("""\d{4,}|(?i)(?:x{2,}|\*{2,})\d{2,}""")

/** Fewer rows than this and a period isn't worth a Home banner. */
internal const val MIN_ROWS_FOR_REVIEW_PROMPT = 20

/** The Home banner's offer: which review, and the key that marks it handled. */
data class ReviewPrompt(val kind: ReviewKind, val key: String, val start: LocalDate, val end: LocalDate)

/** The day in December the year's banner starts, while people are looking back on it. */
private const val YEAR_PROMPT_FROM_DAY = 26

/**
 * From 26 December to the end of January the banner is the year, until it's opened or
 * dismissed (one key, so it's offered once); every other time, the cycle that just
 * finished. Before 1 January that is the year so far. Keys: "2026" for a year, the month the cycle
 * ended in ("2026-10") for a cycle, which on calendar cycles is the value stored before.
 */
internal suspend fun reviewPromptFor(
    today: LocalDate,
    cycleStartDay: Int,
    handledYear: String?,
    handledMonth: String?,
    rowCount: suspend (LocalDate, LocalDate) -> Int,
): ReviewPrompt? {
    if (today.monthValue == 1 || (today.monthValue == 12 && today.dayOfMonth >= YEAR_PROMPT_FROM_DAY)) {
        val offset = defaultReviewOffset(ReviewKind.YEAR, today)
        val year = reviewRange(ReviewKind.YEAR, offset, today, cycleStartDay, DayOfWeek.MONDAY)
        val key = year.start.year.toString()
        if (handledYear != key && rowCount(year.start, year.end) >= MIN_ROWS_FOR_REVIEW_PROMPT) {
            return ReviewPrompt(ReviewKind.YEAR, key, year.start, year.end)
        }
    }
    val cycle = reviewRange(ReviewKind.MONTH, -1, today, cycleStartDay, DayOfWeek.MONDAY)
    val key = YearMonth.from(cycle.end).toString()
    if (handledMonth == key || rowCount(cycle.start, cycle.end) < MIN_ROWS_FOR_REVIEW_PROMPT) return null
    return ReviewPrompt(ReviewKind.MONTH, key, cycle.start, cycle.end)
}

/** Whether a cycle is exactly one calendar month, so a month's name is the right label for it. */
internal fun isCalendarMonth(start: LocalDate, end: LocalDate): Boolean =
    start.dayOfMonth == 1 && end == YearMonth.from(start).atEndOfMonth()
