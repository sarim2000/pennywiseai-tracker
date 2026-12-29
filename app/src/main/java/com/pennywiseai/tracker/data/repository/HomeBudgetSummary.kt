package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.entity.BudgetEntity
import com.pennywiseai.tracker.data.database.entity.BudgetGroupType
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.BudgetPeriodType
import com.pennywiseai.tracker.data.database.entity.BudgetScope
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.ledger.forTotals
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Home's budget carousel in unified mode: every budget's spend and limit converted
 * into [displayCurrency] ([baseCurrency] is the currency limits are stored in), each
 * budget over its own current window. Native mode reads the repository's summary instead.
 *
 * Not the same as the Budgets screen's unified summary (`BudgetSummaryProvider`): that one
 * also bounds income to the page window and fills `pageWindow`.
 */
internal suspend fun homeBudgetSummary(
    raw: BudgetGroupSpendingRaw,
    displayCurrency: String,
    baseCurrency: String,
    convert: suspend (amount: BigDecimal, from: String, to: String) -> BigDecimal?
): BudgetOverallSummary {
    // Per-budget current window for the "X days remaining" math
    // on the home card. The repo's `raw.daysRemaining` is hard-
    // coded to 0 (legacy) so we recompute it from the per-budget
    // current window the repo just resolved — that's how the
    // home pill knows "1 day remaining" is wrong.
    fun daysRemainingFor(budget: BudgetEntity): Int {
        val w = raw.currentWindows[budget.id] ?: return 0
        val today = raw.today
        return (ChronoUnit.DAYS.between(today, w.end).toInt() + 1)
            .coerceIn(0, w.days)
    }
    fun daysElapsedFor(budget: BudgetEntity): Int {
        val w = raw.currentWindows[budget.id] ?: return 0
        val today = raw.today
        return (ChronoUnit.DAYS.between(w.start, today).toInt() + 1)
            .coerceIn(1, w.days)
    }

    // Exclude a Refund from totalIncome only when it's also being subtracted
    // from a category by aggregateBudgetCategorySpending (categorised refund);
    // orphaned DEDUCT_SPENT income stays in the total so netSavings doesn't
    // understate.
    val analyticsTransactions = raw.allTransactions.forTotals()
    var totalIncome = BigDecimal.ZERO
    for (txWithSplits in analyticsTransactions) {
        val tx = txWithSplits.transaction
        if (tx.transactionType != TransactionType.INCOME) continue
        if (tx.budgetImpactType == BudgetImpactType.DEDUCT_SPENT &&
            tx.budgetCategory != null
        ) continue
        totalIncome = totalIncome.add(
            convert(tx.amount, tx.currency, displayCurrency)
                ?: continue // never-rated pair — skip, don't face-value (#670)
        )
    }

    // Route through the shared aggregator so Refund (DEDUCT_SPENT) and
    // Extra budget (ADD_TO_LIMIT) take effect on the home carousel the same
    // way they do on the Budgets screen and the widget. Per budget, over its
    // own current window: allTransactions spans every budget's windows this
    // month, so a weekly budget would otherwise count earlier weeks too.
    val toDisplay: suspend (String, BigDecimal) -> BigDecimal? = { fromCurrency, amount ->
        convert(amount, fromCurrency, displayCurrency)
    }
    fun inWindow(window: BudgetWindow?) = if (window == null) analyticsTransactions else analyticsTransactions.filter {
        val d = it.transaction.dateTime.toLocalDate()
        !d.isBefore(window.start) && !d.isAfter(window.end)
    }

    val groupSpendingList = raw.budgetsWithCategories.map { group ->
        val isTrackingAll = group.categories.isEmpty()
        val window = raw.currentWindows[group.budget.id]
        // A rollover budget adds up as the Budgets screen and its carry do: over its
        // window up to today. Other category budgets keep Home's own sum. Either way a
        // parent row counts its sub-categories (#374) but for one with its own row
        // (#1425). A type-bucket row (the Investments target) reads its bucket either
        // way, as on the Budgets screen and the widget.
        val rollover = group.budget.rolloverEnabled
        val transactions = (if (rollover) raw.currentWindowTransactions(group.budget.id) else null)
            ?: inWindow(window).countedBy(group, raw.scopes)
        val (categoryAmounts, categoryLimitBoosts, typeAmounts) = aggregateBudgetCategorySpending(
            transactions = transactions,
            convertSplit = toDisplay,
            convertIncome = { tx -> toDisplay(tx.currency, tx.amount) },
            parentOf = group.lineParents(raw.parentOf)
        )
        val daysRemaining = daysRemainingFor(group.budget)
        val daysElapsed = daysElapsedFor(group.budget)
        val catSpending = group.categories.map { cat ->
            val actual = if (cat.matchType != null) {
                typeAmounts[cat.matchType] ?: BigDecimal.ZERO
            } else {
                categoryAmounts[cat.categoryName] ?: BigDecimal.ZERO
            }
            val convertedBudget = convert(cat.budgetAmount, baseCurrency, displayCurrency) ?: BigDecimal.ZERO
            val effectiveBudget = convertedBudget +
                (if (cat.matchType != null) BigDecimal.ZERO else categoryLimitBoosts[cat.categoryName] ?: BigDecimal.ZERO)
            val pctUsed = if (effectiveBudget > BigDecimal.ZERO) {
                (actual.toFloat() / effectiveBudget.toFloat() * 100f).coerceAtLeast(0f)
            } else 0f
            val dailySpend = if (daysElapsed > 0 && actual > BigDecimal.ZERO) {
                actual.divide(BigDecimal(daysElapsed), 0, RoundingMode.HALF_UP)
            } else BigDecimal.ZERO
            BudgetCategorySpending(
                categoryName = cat.categoryName,
                budgetAmount = effectiveBudget,
                actualAmount = actual,
                percentageUsed = pctUsed,
                dailySpend = dailySpend
            )
        }
        val convertedGroupLimit = convert(
            group.budget.limitAmount, baseCurrency, displayCurrency
        ) ?: BigDecimal.ZERO
        // "Category Limits" are optional — the group-level limit is the
        // source of truth when set (including when isTrackingAll), with
        // the per-cat sum as a fallback for budgets that only define
        // per-cat amounts.
        val carry = raw.carryFor(group, displayCurrency, baseCurrency, toDisplay)
        val totalBudget = carry.appliedTo(
            if (convertedGroupLimit > BigDecimal.ZERO) {
                convertedGroupLimit
            } else {
                catSpending.fold(BigDecimal.ZERO) { acc, c -> acc + c.budgetAmount }
            }
        )
        // All spending adds up as on the Budgets screen, investments left out.
        val totalActual = when {
            rollover || isTrackingAll -> budgetSpend(group, transactions, raw.parentOf, toDisplay).amount
            else -> catSpending.fold(BigDecimal.ZERO) { acc, c -> acc + c.actualAmount }
        }
        val remaining = totalBudget - totalActual
        val pctUsed = budgetPercentUsed(totalActual, totalBudget, carry.amount.amount)
        val dailyAllowance = if (daysRemaining > 0 && remaining > BigDecimal.ZERO) {
            remaining.divide(BigDecimal(daysRemaining), 0, RoundingMode.HALF_UP)
        } else BigDecimal.ZERO
        BudgetGroupSpending(
            group = group,
            categorySpending = if (isTrackingAll) emptyList() else catSpending,
            totalBudget = totalBudget,
            totalActual = totalActual,
            remaining = remaining,
            percentageUsed = pctUsed,
            dailyAllowance = dailyAllowance,
            daysRemaining = daysRemaining,
            daysElapsed = daysElapsed,
            isTrackingAllExpenses = isTrackingAll,
            // The window the repo resolved, as the single-currency path sets it;
            // without it the window defaults to today..today with 0 days.
            windowStart = window?.start ?: LocalDate.now(),
            windowEnd = window?.end ?: LocalDate.now(),
            windowDays = window?.days ?: 0,
            periodType = group.budget.periodType,
            carry = carry.amount.amount,
            carryGap = carry.gap,
            scopeName = raw.scopes.name(group.budget.scope),
            oneOffSpend = budgetOneOffs(group, transactions, raw.parentOf, daysElapsed, raw.payeeHistory(group), toDisplay)
        )
    }

    val limitGroups = groupSpendingList.filter { it.group.budget.groupType == BudgetGroupType.LIMIT }
    val targetGroups = groupSpendingList.filter { it.group.budget.groupType == BudgetGroupType.TARGET }
    val expectedGroups = groupSpendingList.filter { it.group.budget.groupType == BudgetGroupType.EXPECTED }

    val totalLimitBudget = limitGroups.fold(BigDecimal.ZERO) { acc, g -> acc + g.totalBudget }
    val totalLimitSpent = limitGroups.fold(BigDecimal.ZERO) { acc, g -> acc + g.totalActual }
    val netSavings = totalIncome - totalLimitSpent
    val savingsRate = if (totalIncome > BigDecimal.ZERO) {
        (netSavings.toFloat() / totalIncome.toFloat() * 100f)
    } else 0f
    val limitRemaining = totalLimitBudget - totalLimitSpent
    // Page-level "daysRemaining" picks the first budget's current
    // window — matches the home carousel's hero card.
    val pageDaysRemaining = groupSpendingList.firstOrNull()?.daysRemaining ?: 0
    val dailyAllowance = if (pageDaysRemaining > 0 && limitRemaining > BigDecimal.ZERO) {
        limitRemaining.divide(BigDecimal(pageDaysRemaining), 0, RoundingMode.HALF_UP)
    } else BigDecimal.ZERO

    return BudgetOverallSummary(
        groups = groupSpendingList,
        totalIncome = totalIncome,
        totalLimitBudget = totalLimitBudget,
        totalLimitSpent = totalLimitSpent,
        totalTargetGoal = targetGroups.fold(BigDecimal.ZERO) { acc, g -> acc + g.totalBudget },
        totalTargetActual = targetGroups.fold(BigDecimal.ZERO) { acc, g -> acc + g.totalActual },
        totalExpectedBudget = expectedGroups.fold(BigDecimal.ZERO) { acc, g -> acc + g.totalBudget },
        totalExpectedActual = expectedGroups.fold(BigDecimal.ZERO) { acc, g -> acc + g.totalActual },
        netSavings = netSavings,
        savingsRate = savingsRate,
        dailyAllowance = dailyAllowance,
        daysRemaining = pageDaysRemaining,
        currency = displayCurrency
    )
}

/**
 * The budget Home's hero leads with: a spending limit on all expenses whose window runs
 * today. A monthly one wins, since the hero speaks of the month; otherwise the longest
 * window. One limited to some accounts or a profile isn't all expenses. Null when there's
 * none. The Budget widget shows the same budget (#1420). With Home on one profile
 * ([profileId]), only that profile's own budget for all its spending will do: the overall
 * one counts everyone's.
 */
internal fun BudgetOverallSummary.heroBudgetGroup(today: LocalDate, profileId: Long? = null): BudgetGroupSpending? = groups.filter {
    it.isTrackingAllExpenses && it.group.budget.scope == BudgetScope(profileId) && it.group.budget.groupType == BudgetGroupType.LIMIT && it.hasLimit &&
        it.windowDays > 0 && !today.isBefore(it.windowStart) && !today.isAfter(it.windowEnd)
}.maxWithOrNull(compareBy({ it.periodType == BudgetPeriodType.MONTHLY }, { it.windowDays }))
