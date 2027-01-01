package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.BudgetWithCategories
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionWithSplits
import com.pennywiseai.tracker.data.database.entity.countedCategory
import com.pennywiseai.tracker.data.ledger.forTotals
import com.pennywiseai.tracker.domain.spending.BudgetRollover
import com.pennywiseai.tracker.domain.spending.PayeeHistory
import com.pennywiseai.tracker.domain.spending.Payment
import com.pennywiseai.tracker.domain.spending.oneOffs
import com.pennywiseai.tracker.utils.Money
import java.math.BigDecimal
import java.math.MathContext

/** Why a budget carried nothing: some of last period's spending couldn't be counted. */
enum class CarryGap {
    /** Unified mode: it had no exchange rate. */
    NO_RATE
}

/**
 * What a budget carries into the period on screen, in that screen's currency.
 * [gap]: some of last period's spending couldn't be counted, so nothing was
 * carried rather than guess.
 */
data class BudgetCarry(val amount: Money, val gap: CarryGap? = null) {
    val incomplete: Boolean get() = gap != null

    /** [limit] (this budget's limit in [amount]'s currency) with the carry added. */
    fun appliedTo(limit: BigDecimal): BigDecimal =
        BudgetRollover.effectiveLimit(Money(limit, amount.currency), amount).amount

    companion object {
        fun none(currency: String) = BudgetCarry(Money.zero(currency))
    }
}

/**
 * Percent of [limit] (with [carry] already in it) that [spent] used. Rollover can
 * carry a budget's limit down to 0 (a negative [carry]): that limit is all used up.
 */
fun budgetPercentUsed(spent: BigDecimal, limit: BigDecimal, carry: BigDecimal): Float = when {
    limit.signum() > 0 -> (spent.toFloat() / limit.toFloat() * 100f).coerceAtLeast(0f)
    carry.signum() < 0 -> 100f
    else -> 0f
}

/**
 * The budget's own limit in its stored (base) currency: the group limit, or the sum
 * of its categories' when it has none. Never a limit something was already added to.
 */
fun BudgetWithCategories.baseLimit(): BigDecimal =
    budget.limitAmount.takeIf { it.signum() > 0 }
        ?: categories.fold(BigDecimal.ZERO) { sum, c -> sum + c.budgetAmount }

/**
 * The one place every budget figure gets its carry from. [previous] holds the
 * transactions of the period the budget carries from (null: it carries nothing; see
 * [BudgetRollover.sourceWindow]), in every currency. [convert] puts an amount into
 * [currency] and returns null without a rate; limits are stored in [baseCurrency].
 */
suspend fun budgetCarry(
    group: BudgetWithCategories,
    previous: List<TransactionWithSplits>?,
    currency: String,
    baseCurrency: String,
    parentOf: Map<String, String>,
    convert: suspend (fromCurrency: String, amount: BigDecimal) -> BigDecimal?
): BudgetCarry {
    if (previous == null) return BudgetCarry.none(currency)
    val base = convert(baseCurrency, group.baseLimit()) ?: return BudgetCarry(Money.zero(currency), CarryGap.NO_RATE)
    val spend = budgetSpend(group, previous, parentOf, convert)
    val spent = spend.takeUnless { it.incomplete }?.amount
    // Last period's limit as its card showed it: a budget made of category limits
    // (no overall limit) adds its extra-budget boosts to them, so they count here too.
    val limit = if (group.budget.limitAmount.signum() > 0) base else base + spend.boost
    return BudgetCarry(
        BudgetRollover.carry(Money(limit, currency), spent?.let { Money(it, currency) }, cap = Money(base, currency)),
        CarryGap.NO_RATE.takeIf { spent == null }
    )
}

/**
 * [parentOf] (sub-category → parent) as this budget's category lines read it, in both
 * currency modes and on every surface: a sub-category's spend counts toward its parent's
 * line unless the sub-category has a line of its own in this budget (#1425).
 */
fun BudgetWithCategories.lineParents(parentOf: Map<String, String>): Map<String, String> =
    parentOf - categories.filter { it.matchType == null }.map { it.categoryName }.toSet()

/**
 * The line a [category]'s spend and refunds count toward on this budget's pace chart, as
 * [budgetSpend] adds them up, or null for none: a category line ([lineParents]), or for a
 * budget with no categories, each top-level category.
 */
fun BudgetWithCategories.paceLineOf(parentOf: Map<String, String>): (String) -> String? {
    if (categories.isEmpty()) return { parentOf[it] ?: it }
    val lines = categories.filter { it.matchType == null }.map { it.categoryName }.toSet()
    val parents = lineParents(parentOf)
    return { category -> category.takeIf { it in lines } ?: parents[category]?.takeIf { it in lines } }
}

/**
 * A pace chart's running spend, [days] long: each line's running net floored at zero, as the
 * total floors each line's refunds ([aggregateBudgetCategorySpending]), so a refund can't take
 * the chart below zero or below where the total ends (#1381).
 */
internal class PaceLines(private val days: Int) {
    private val daily = mutableMapOf<String, Array<BigDecimal>>()

    fun add(line: String, day: Int, amount: BigDecimal) {
        daily.getOrPut(line) { Array(days) { BigDecimal.ZERO } }[day] += amount
    }

    fun cumulative(upTo: Int): List<BigDecimal> {
        val lines = daily.values.toList()
        val running = Array(lines.size) { BigDecimal.ZERO }
        return (0 until upTo).map { day ->
            lines.indices.sumOf { l ->
                running[l] += lines[l][day]
                running[l].coerceAtLeast(BigDecimal.ZERO)
            }
        }
    }

    companion object {
        /** A type bucket's line: no category can be named this. */
        fun typeLine(type: String) = "\u0000$type"
    }
}

/** The even spending plan through each day in the visible part of the budget window. */
internal fun plannedPace(budget: BigDecimal, windowDays: Int, daysElapsed: Int): List<BigDecimal> {
    if (budget.signum() <= 0 || windowDays <= 0) return emptyList()
    return (1..daysElapsed).map { day ->
        (budget * day.toBigDecimal()).divide(windowDays.toBigDecimal(), MathContext.DECIMAL128)
    }
}

/**
 * What a budget spent, in [convert]'s currency. [incomplete]: some of it had no
 * rate, so [amount] leaves it out. [boost]: extra budget (ADD_TO_LIMIT income)
 * that raised its category limits.
 */
data class BudgetSpend(val amount: BigDecimal, val incomplete: Boolean = false, val boost: BigDecimal = BigDecimal.ZERO)

/**
 * A budget's spending as its carry adds it up: every expense for a budget with no
 * categories, else its own categories (a parent covering its sub-categories, #374,
 * but for one with its own line: [lineParents]) and type buckets, refunds taken off.
 * Investments count only in a type bucket for them: money put into one isn't
 * spending, as Home's "Spent this month" says. A
 * budget with rollover on shows the same sum live (Budgets card, Home, Budget
 * History), so what it shows spent is what it carries, and so does one with no
 * categories, rollover or not; other rollover-off budgets keep each screen's own
 * sum. Spending [convert] has no rate for is left out and marked
 * [BudgetSpend.incomplete]. Outside unified mode, pass only the budget's own
 * currency's [transactions] and a [convert] that keeps amounts as they are.
 */
internal suspend fun budgetSpend(
    group: BudgetWithCategories,
    transactions: List<TransactionWithSplits>,
    parentOf: Map<String, String>,
    convert: suspend (fromCurrency: String, amount: BigDecimal) -> BigDecimal?
): BudgetSpend {
    val counted = transactions.forTotals()
    if (group.categories.isEmpty()) {
        // Credited to parents so a refund filed under a parent comes off its
        // sub-categories' spending; only top-level categories are summed, so each
        // row counts once.
        val all = aggregateBudgetCategorySpending(
            counted, convertSplit = convert, convertIncome = { convert(it.currency, it.amount) }, parentOf = parentOf
        )
        val topLevel = all.categoryAmounts.filterKeys { it !in parentOf }.values
        return BudgetSpend(topLevel.fold(BigDecimal.ZERO, BigDecimal::add), all.skippedCategories.isNotEmpty())
    }
    // Each line counts its own spend, so the lines add up to the total with nothing twice.
    val agg = aggregateBudgetCategorySpending(
        counted, convertSplit = convert, convertIncome = { convert(it.currency, it.amount) }, parentOf = group.lineParents(parentOf)
    )
    val categories = group.categories.filter { it.matchType == null }.map { it.categoryName }.toSet()
    val types = group.categories.mapNotNull { it.matchType }.toSet()
    return BudgetSpend(
        categories.fold(BigDecimal.ZERO) { sum, name -> sum + (agg.categoryAmounts[name] ?: BigDecimal.ZERO) } +
            types.fold(BigDecimal.ZERO) { sum, type -> sum + (agg.typeAmounts[type] ?: BigDecimal.ZERO) },
        categories.any { it in agg.skippedCategories } || types.any { it in agg.skippedTypes },
        // Every category row's boost, as the card's per-category limits add them.
        group.categories.filter { it.matchType == null }
            .fold(BigDecimal.ZERO) { sum, c -> sum + (agg.categoryLimitBoosts[c.categoryName] ?: BigDecimal.ZERO) }
    )
}

/**
 * How much of what [group] counts in [transactions] won't repeat this period ([oneOffs]), so a
 * forecast doesn't multiply it. Each line's part is at most what the line has left after its
 * refunds. Counts rows and converts as [budgetSpend] does.
 */
internal suspend fun budgetOneOffs(
    group: BudgetWithCategories,
    transactions: List<TransactionWithSplits>,
    parentOf: Map<String, String>,
    daysElapsed: Int,
    history: PayeeHistory,
    convert: suspend (fromCurrency: String, amount: BigDecimal) -> BigDecimal?
): BigDecimal {
    val lineOf = group.paceLineOf(parentOf)
    val types = group.categories.mapNotNull { it.matchType }.toSet()
    val left = mutableMapOf<String, BigDecimal>()
    val payments = transactions.forTotals().mapNotNull { row ->
        val tx = row.transaction
        val byLine = mutableMapOf<String, BigDecimal>()
        when {
            tx.transactionType == TransactionType.INCOME -> {
                val line = tx.budgetCategory?.takeIf { tx.budgetImpactType == BudgetImpactType.DEDUCT_SPENT }?.let(lineOf)
                if (line != null) convert(tx.currency, tx.amount)?.let { left.merge(line, -it, BigDecimal::add) }
            }
            tx.transactionType == TransactionType.TRANSFER -> Unit
            tx.transactionType in BudgetGroupRepository.BUDGET_TYPE_BUCKETS ->
                if (tx.transactionType.name in types) {
                    convert(tx.currency, tx.amount)?.let { byLine[PaceLines.typeLine(tx.transactionType.name)] = it }
                }
            else -> for ((category, amount) in row.getAmountByCategory()) {
                val line = lineOf(countedCategory(category)) ?: continue
                convert(tx.currency, amount)?.let { byLine.merge(line, it, BigDecimal::add) }
            }
        }
        byLine.forEach { (line, amount) -> left.merge(line, amount, BigDecimal::add) }
        val counted = byLine.values.fold(BigDecimal.ZERO, BigDecimal::add)
        if (counted.signum() <= 0) null else Payment(tx.merchantName, counted, history.rhythmOf(tx), byLine)
    }
    return oneOffs(payments, daysElapsed).flatMap { it.byLine.entries }
        .groupBy({ it.key }, { it.value })
        .map { (line, amounts) -> amounts.fold(BigDecimal.ZERO, BigDecimal::add).min(left.getValue(line)).max(BigDecimal.ZERO) }
        .fold(BigDecimal.ZERO, BigDecimal::add)
}
