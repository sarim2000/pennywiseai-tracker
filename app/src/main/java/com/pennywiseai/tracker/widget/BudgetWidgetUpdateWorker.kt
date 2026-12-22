package com.pennywiseai.tracker.widget

import android.content.Context
import androidx.glance.appwidget.updateAll
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pennywiseai.tracker.data.currency.CurrencyConversionService
import com.pennywiseai.tracker.data.database.entity.BudgetGroupType
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.BudgetPeriodType
import com.pennywiseai.tracker.data.database.entity.BudgetWithCategories
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionWithSplits
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.BudgetCarry
import com.pennywiseai.tracker.data.repository.BudgetCategorySpending
import com.pennywiseai.tracker.data.repository.BudgetGroupRepository
import com.pennywiseai.tracker.data.repository.BudgetGroupSpending
import com.pennywiseai.tracker.data.repository.BudgetGroupSpendingRaw
import com.pennywiseai.tracker.data.repository.BudgetOverallSummary
import com.pennywiseai.tracker.data.repository.aggregateBudgetCategorySpending
import com.pennywiseai.tracker.data.repository.budgetPercentUsed
import com.pennywiseai.tracker.data.repository.budgetSpend
import com.pennywiseai.tracker.data.repository.countedBy
import com.pennywiseai.tracker.data.repository.heroBudgetGroup
import com.pennywiseai.tracker.data.repository.homeBudgetSummary
import com.pennywiseai.tracker.data.repository.lineParents
import com.pennywiseai.tracker.domain.model.BudgetCycle
import com.pennywiseai.tracker.domain.spending.budgetPace
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit

@HiltWorker
class BudgetWidgetUpdateWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val budgetGroupRepository: BudgetGroupRepository,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val currencyConversionService: CurrencyConversionService
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        private const val WORK_NAME = "budget_widget_update"
        private const val WORK_NAME_PERIODIC = "budget_widget_update_periodic"

        fun enqueueOneShot(context: Context) {
            val request = OneTimeWorkRequestBuilder<BudgetWidgetUpdateWorker>().build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request)
        }

        fun enqueuePeriodicUpdate(context: Context) {
            val request = PeriodicWorkRequestBuilder<BudgetWidgetUpdateWorker>(
                30, TimeUnit.MINUTES
            ).build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(
                    WORK_NAME_PERIODIC,
                    ExistingPeriodicWorkPolicy.KEEP,
                    request
                )
        }

        fun cancelPeriodicUpdate(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME_PERIODIC)
        }
    }

    override suspend fun doWork(): Result {
        return try {
            val isUnifiedMode = userPreferencesRepository.unifiedCurrencyMode.first()
            val baseCurrency = userPreferencesRepository.baseCurrency.first()
            val displayCurrency = userPreferencesRepository.displayCurrency.first()
            val currency = if (isUnifiedMode) displayCurrency else baseCurrency

            val today = java.time.LocalDate.now()
            val startDay = userPreferencesRepository.getBudgetCycleStartDay()
            // Use today's calendar month, not the cycle's start month —
            // same fix as the home viewmodel. For a user on startDay=25
            // viewing today=Jul 1, cycleStartYm was June, which made
            // isCurrentMonth=false in the repo and the widget treated
            // the current cycle as historical (daysRemaining=0, no
            // daily allowance). The per-budget current window is
            // resolved by resolveBudgetWindow inside the repo
            // regardless of which calendar month the page is on.
            val todayYm = java.time.YearMonth.of(today.year, today.monthValue)
            val prevCycle = BudgetCycle.previousCycle(
                BudgetCycle.currentCycle(today, startDay), startDay
            )
            // Use the end date of the previous cycle to derive the display month.
            // Using prevCycle.first is wrong for non-default start days: e.g.
            // startDay=25 → prevCycle = May 25–Jun 24, first = May, but
            // getGroupSpending(May) resolves to Apr 25–May 24 (two cycles ago).
            // prevCycle.second = Jun 24 → June → getGroupSpending(June) correctly
            // resolves to May 25–Jun 24.
            val prevCycleStartYm = java.time.YearMonth.from(prevCycle.second)

            val summary = if (isUnifiedMode) {
                val raw = budgetGroupRepository.getGroupSpendingAllCurrencies(
                    todayYm.year, todayYm.monthValue
                ).first()

                // Reuse the same aggregator the Budgets screen uses so the widget
                // applies Refund (DEDUCT_SPENT) and Extra budget (ADD_TO_LIMIT)
                // identically. Refunds shrink categoryAmounts (floored at zero) and
                // are excluded from totalIncome; Extra budget bumps the displayed
                // category budget via categoryLimitBoosts and stays in income.
                // Null = no rate for this pair; the aggregator leaves the row out
                // rather than counting a face-value foreign amount (#670).
                val convertSplit: suspend (String, BigDecimal) -> BigDecimal? =
                    { fromCurrency, amount ->
                        currencyConversionService.convertAmountOrNull(amount, fromCurrency, displayCurrency)
                    }

                val convertIncome: suspend (TransactionEntity) -> BigDecimal? = { tx ->
                    currencyConversionService.convertAmountOrNull(tx.amount, tx.currency, displayCurrency)
                }

                suspend fun incomeIn(rows: List<TransactionWithSplits>): BigDecimal {
                    var income = BigDecimal.ZERO
                    for (txWithSplits in rows) {
                        val tx = txWithSplits.transaction
                        if (tx.transactionType != TransactionType.INCOME) continue
                        // Only exclude a Refund from income when it's actually being
                        // deducted from a category by aggregateBudgetCategorySpending
                        // (i.e. budgetCategory is set). An "orphaned" DEDUCT_SPENT
                        // with no category isn't subtracted from spend, so dropping it
                        // from income too would understate netSavings.
                        if (tx.budgetImpactType == BudgetImpactType.DEDUCT_SPENT &&
                            tx.budgetCategory != null
                        ) continue
                        // Skip unconvertible income so it doesn't inflate netSavings
                        // at face value (#670).
                        income += convertIncome(tx) ?: continue
                    }
                    return income
                }

                val totalIncome = incomeIn(raw.allTransactions)

                // Each budget's carry, worked out once for the figures and the owl's pace.
                val carries = raw.budgetsWithCategories.associate { group ->
                    group.budget.id to raw.carryFor(group, displayCurrency, baseCurrency, convertSplit)
                }
                val convertLimit: suspend (BigDecimal) -> BigDecimal =
                    { amount -> currencyConversionService.convertAmount(amount, baseCurrency, displayCurrency) }
                val groupSpendingList = unifiedGroupSpending(raw, carries, convertSplit, convertLimit, ownWindows = false)

                val limitGroups = groupSpendingList.filter { it.group.budget.groupType == BudgetGroupType.LIMIT }
                val totalLimitBudget = limitGroups.fold(BigDecimal.ZERO) { acc, g -> acc + g.totalBudget }
                val totalLimitSpent = limitGroups.fold(BigDecimal.ZERO) { acc, g -> acc + g.totalActual }

                // Previous month savings for delta — same aggregator, same currency
                // converters, and each LIMIT budget's lines counted as the current side
                // counts them (a parent's line takes in its sub-categories, #1425), so the
                // delta isn't skewed by different logic on either side. Type buckets come
                // from prevTypeAmounts, not prevCategoryAmounts.
                var prevLimitSpent = BigDecimal.ZERO
                for (group in raw.budgetsWithCategories) {
                    if (group.budget.groupType != BudgetGroupType.LIMIT) continue
                    val prevTransactions = raw.prevCycleTransactions.countedBy(group.budget, raw.scopes)
                    // One limited to some accounts, with no categories, has no lines to add up below.
                    if (group.categories.isEmpty() && group.budget.scope.isLimited) {
                        prevLimitSpent += budgetSpend(group, prevTransactions, raw.parentOf, convertSplit).amount
                        continue
                    }
                    val (prevCategoryAmounts, _, prevTypeAmounts) = aggregateBudgetCategorySpending(
                        transactions = prevTransactions,
                        convertSplit = convertSplit,
                        convertIncome = convertIncome,
                        parentOf = group.lineParents(raw.parentOf)
                    )
                    for (cat in group.categories) {
                        prevLimitSpent += (if (cat.matchType != null) prevTypeAmounts[cat.matchType]
                        else prevCategoryAmounts[cat.categoryName]) ?: BigDecimal.ZERO
                    }
                }

                val prevIncome = incomeIn(raw.prevCycleTransactions)

                // The owl paces each budget on its own window's spending, as its Budgets card does.
                val own = unifiedGroupSpending(raw, carries, convertSplit, convertLimit, ownWindows = true)

                // Home's summary picks the hero, so the widget shows what Home's hero does.
                widgetBudgetFigures(
                    homeBudgetSummary(raw, displayCurrency, baseCurrency) { amount, from, to ->
                        currencyConversionService.convertAmountOrNull(amount, from, to)
                    },
                    today,
                    pageLimitBudget = totalLimitBudget,
                    pageLimitSpent = totalLimitSpent,
                    pageGroups = groupSpendingList,
                    pageDaysRemaining = raw.daysRemaining,
                    // totalIncome is read from allTransactions: every budget's windows on the page.
                    incomeFrom = raw.windowedSpend.minOfOrNull { it.window.start } ?: today,
                    income = totalIncome,
                    incomeCurrency = displayCurrency,
                    prevSavings = prevIncome - prevLimitSpent
                ).copy(
                    currency = currency,
                    overPace = widgetOverPace(today, own),
                    fastBudget = widgetFastBudget(today, own)
                )
            } else {
                val spending = budgetGroupRepository.getGroupSpending(
                    todayYm.year, todayYm.monthValue, currency
                ).first()

                // Get previous month spending for delta calculation
                val prevSpending = budgetGroupRepository.getGroupSpending(
                    prevCycleStartYm.year, prevCycleStartYm.monthValue, currency
                ).first()

                // The same summary Home reads in this mode.
                widgetBudgetFigures(
                    spending,
                    today,
                    pageLimitBudget = spending.totalLimitBudget,
                    pageLimitSpent = spending.totalLimitSpent,
                    pageGroups = spending.groups,
                    pageDaysRemaining = spending.daysRemaining,
                    incomeFrom = spending.pageWindow.start,
                    income = spending.totalIncome,
                    incomeCurrency = currency,
                    prevSavings = prevSpending.netSavings
                ).copy(
                    currency = currency,
                    overPace = widgetOverPace(today, spending.groups),
                    fastBudget = widgetFastBudget(today, spending.groups)
                )
            }

            BudgetWidgetDataStore.update(applicationContext, summary)
            BudgetWidget().updateAll(applicationContext)
            // The summary widget leads with what's left of this budget.
            SpendingSummaryWidget().updateAll(applicationContext)

            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }
}

/**
 * The widget's figures. When Home's hero leads with a budget (an all-spending limit
 * running [today], picked from Home's [summary]), the widget shows that budget alone: it
 * already covers what a category budget spends, so adding the two counts that spending
 * twice (#1420). The limit, spend and per-day figure are that budget's, and Saved /
 * Overspent is [income] less its spend, with no arrow: [prevSavings] is last period's
 * income less every limit's spend, not this budget's. Its spend only stands in for a
 * monthly budget in [incomeCurrency] whose window starts no later than [incomeFrom] (the
 * first day [income] counts), so no income is set against spending it leaves out;
 * otherwise savings fall back as below.
 *
 * With no such budget, the page's figures stand, as before: [pageLimitBudget] and
 * [pageLimitSpent] (every transaction on the page, not each budget's own window), the
 * per-day figure what's left over [pageDaysRemaining], and Saved / Overspent [income]
 * less [pageLimitSpent], its arrow against [prevSavings].
 */
internal fun widgetBudgetFigures(
    summary: BudgetOverallSummary,
    today: LocalDate,
    pageLimitBudget: BigDecimal,
    pageLimitSpent: BigDecimal,
    pageGroups: List<BudgetGroupSpending>,
    pageDaysRemaining: Int,
    incomeFrom: LocalDate,
    income: BigDecimal,
    incomeCurrency: String,
    prevSavings: BigDecimal
): BudgetWidgetData {
    val hero = summary.heroBudgetGroup(today)
    val limit = hero?.totalBudget ?: pageLimitBudget
    val spent = hero?.totalActual ?: pageLimitSpent
    val remaining = limit - spent
    val usage = widgetLimitUsage(limit, spent, hero?.let { listOf(it) } ?: pageGroups)
    val dailyAllowance = hero?.dailyAllowance ?: if (pageDaysRemaining > 0 && remaining > BigDecimal.ZERO) {
        remaining.divide(BigDecimal(pageDaysRemaining), 0, RoundingMode.HALF_UP)
    } else BigDecimal.ZERO
    // A weekly hero's spend, or a month that starts after the income does, would overstate savings.
    val savingsHero = hero?.takeIf {
        summary.currency == incomeCurrency && it.periodType == BudgetPeriodType.MONTHLY && !it.windowStart.isAfter(incomeFrom)
    }
    val netSavings = income - (savingsHero?.totalActual ?: pageLimitSpent)
    return BudgetWidgetData(
        totalSpent = spent,
        totalLimit = limit,
        hasLimit = usage.hasLimit,
        remaining = remaining,
        percentageUsed = usage.percentageUsed,
        dailyAllowance = dailyAllowance,
        totalIncome = income,
        netSavings = netSavings,
        savingsRate = if (income > BigDecimal.ZERO) netSavings.toFloat() / income.toFloat() * 100f else 0f,
        savingsDelta = if (savingsHero != null) null else netSavings - prevSavings,
        currency = summary.currency
    )
}

internal data class WidgetLimitUsage(val percentageUsed: Float, val hasLimit: Boolean)

/**
 * How much of the page's spending limits ([budget] with every carry in it, [spent]:
 * the totals the widget shows) is used. Rollover can carry every limit down to 0:
 * that's used up, not "no budget". [groups] give the carries; a budget left out of
 * the totals (a one-time budget that already ended) has no window and carries nothing.
 */
internal fun widgetLimitUsage(budget: BigDecimal, spent: BigDecimal, groups: List<BudgetGroupSpending>): WidgetLimitUsage {
    val carry = groups.filter { it.group.budget.groupType == BudgetGroupType.LIMIT }
        .fold(BigDecimal.ZERO) { acc, g -> acc + g.carry }
    return WidgetLimitUsage(budgetPercentUsed(spent, budget, carry), (budget - carry).signum() > 0)
}

/**
 * Whether any limit running [today] is a day's budget past an even spend over its own
 * window, as its Budgets card paces it. One budget over pace isn't hidden by another
 * under it. Null when no limit is running.
 */
internal fun widgetOverPace(today: LocalDate, groups: List<BudgetGroupSpending>): Boolean? {
    val paces = runningPaces(today, groups)
    return if (paces.isEmpty()) null else paces.any { it.second > 0 }
}

/** The name of the limit furthest past its pace [today], for the widget to say which one worries the owl (#1444). */
internal fun widgetFastBudget(today: LocalDate, groups: List<BudgetGroupSpending>): String? =
    runningPaces(today, groups).filter { it.second > 0 }.maxByOrNull { it.second }?.first

/** Each limit running [today]: its name and how many days of budget it is past an even spend. */
private fun runningPaces(today: LocalDate, groups: List<BudgetGroupSpending>): List<Pair<String, Int>> = groups.mapNotNull { g ->
    if (g.group.budget.groupType != BudgetGroupType.LIMIT || today !in g.windowStart..g.windowEnd) return@mapNotNull null
    val pace = budgetPace(g.totalActual, g.totalBudget, ChronoUnit.DAYS.between(g.windowStart, today).toInt() + 1, g.windowDays)
        ?: return@mapNotNull null
    g.group.budget.name to pace.daysOver
}

/**
 * Unified mode: each budget's figures in the display currency, refunds and Extra budget
 * applied by the same aggregator as the Budgets screen. A rollover budget counts its own
 * current window, as on Budgets: its spending and its Extra budget, so the carry isn't
 * set against a month of a weekly budget's figures. [ownWindows] counts every budget
 * that way, for the owl's pace; without it the others count every transaction on the
 * page, as the widget's savings figure does. [carries] holds every budget's
 * carry; [convertLimit] puts a stored (base-currency) limit into the display currency.
 */
internal suspend fun unifiedGroupSpending(
    raw: BudgetGroupSpendingRaw,
    carries: Map<Long, BudgetCarry>,
    convertSplit: suspend (String, BigDecimal) -> BigDecimal?,
    convertLimit: suspend (BigDecimal) -> BigDecimal,
    ownWindows: Boolean
): List<BudgetGroupSpending> {
    return raw.budgetsWithCategories.map { group ->
        val isTrackingAll = group.categories.isEmpty()
        val window = raw.currentWindows[group.budget.id]
        val windowTransactions = raw.currentWindowTransactions(group.budget.id).orEmpty()
        val counted = if (ownWindows) windowTransactions else raw.allTransactions.countedBy(group.budget, raw.scopes)
        val rolloverSpend = if (group.budget.rolloverEnabled) {
            budgetSpend(group, windowTransactions, raw.parentOf, convertSplit)
        } else null
        // A parent row counts its sub-categories but for one with its own row (#1425).
        val (categoryAmounts, categoryLimitBoosts, typeAmounts) = aggregateBudgetCategorySpending(
            transactions = counted,
            convertSplit = convertSplit,
            convertIncome = { tx -> convertSplit(tx.currency, tx.amount) },
            parentOf = group.lineParents(raw.parentOf)
        )
        val catSpending = group.categories.map { cat ->
            val actual = if (cat.matchType != null) {
                typeAmounts[cat.matchType] ?: BigDecimal.ZERO
            } else {
                categoryAmounts[cat.categoryName] ?: BigDecimal.ZERO
            }
            val boost = if (cat.matchType != null || rolloverSpend != null) BigDecimal.ZERO
            else categoryLimitBoosts[cat.categoryName] ?: BigDecimal.ZERO
            BudgetCategorySpending(cat.categoryName, convertLimit(cat.budgetAmount) + boost, actual, 0f, BigDecimal.ZERO)
        }
        val convertedGroupLimit = convertLimit(group.budget.limitAmount)
        // "Category Limits" are optional — the group-level limit is the source of truth
        // when set (including when isTrackingAll), with the per-cat sum as a fallback for
        // budgets that only define per-cat amounts. Rollover: the same carry the Budgets
        // screen and Home add.
        val carry = carries.getValue(group.budget.id)
        val totalBudget = carry.appliedTo(
            if (convertedGroupLimit > BigDecimal.ZERO) {
                convertedGroupLimit
            } else {
                catSpending.fold(BigDecimal.ZERO) { acc, c -> acc + c.budgetAmount } + (rolloverSpend?.boost ?: BigDecimal.ZERO)
            }
        )
        val totalActual = when {
            rolloverSpend != null -> rolloverSpend.amount
            // As on the Budgets screen and Home: investments left out.
            isTrackingAll -> budgetSpend(group, counted, raw.parentOf, convertSplit).amount
            else -> catSpending.fold(BigDecimal.ZERO) { acc, c -> acc + c.actualAmount }
        }
        BudgetGroupSpending(
            group,
            if (isTrackingAll) emptyList() else catSpending,
            totalBudget,
            totalActual,
            totalBudget - totalActual,
            0f,
            BigDecimal.ZERO,
            raw.daysRemaining,
            raw.daysElapsed,
            isTrackingAllExpenses = isTrackingAll,
            // The budget's own period, for the owl's pace: not the page's window.
            windowStart = window?.start ?: raw.today,
            windowEnd = window?.end ?: raw.today,
            windowDays = window?.days ?: 0,
            carry = carry.amount.amount,
            carryGap = carry.gap
        )
    }
}
