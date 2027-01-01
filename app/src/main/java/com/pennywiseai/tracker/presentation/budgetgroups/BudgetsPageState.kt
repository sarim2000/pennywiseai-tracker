package com.pennywiseai.tracker.presentation.budgetgroups

import com.pennywiseai.tracker.ui.components.celebration.MonthUnderBudget
import java.time.LocalDate
import java.time.YearMonth

/**
 * The Budgets page month after the date moves from [before] to [now]. A page left on the
 * current month moves on with it (the app kept alive from 28 Dec to 3 Jan lands on January,
 * where the under-budget card shows); a page the user moved to an older month stays put.
 */
internal fun followToday(selected: YearMonth, before: LocalDate, now: LocalDate): YearMonth {
    val current = YearMonth.from(now)
    return if (selected == YearMonth.from(before) && current.isAfter(selected)) current else selected
}

/**
 * [ready] is false until this visit has decided whether [win] exists. The Budgets list
 * waits for that before a deep link scrolls, so a late card can't shift the row.
 */
data class UnderBudgetCardState(val win: MonthUnderBudget? = null, val ready: Boolean = false)

/**
 * Index of [focusBudgetId] in the Budgets lazy list. Keys match that list: goals, the
 * under-budget card, the month selector, then the hero and the other budgets.
 */
internal fun budgetFocusIndex(
    focusBudgetId: Long,
    hasGoals: Boolean,
    hasWin: Boolean,
    heroId: Long?,
    otherIds: List<Long>,
): Int? {
    val keys = ArrayList<Any>(otherIds.size + 3)
    if (hasGoals) keys.add("goals")
    if (hasWin) keys.add("under-budget")
    keys.add("month")
    if (heroId != null) keys.add(heroId)
    keys.addAll(otherIds)
    return keys.indexOf(focusBudgetId).takeIf { it >= 0 }
}
