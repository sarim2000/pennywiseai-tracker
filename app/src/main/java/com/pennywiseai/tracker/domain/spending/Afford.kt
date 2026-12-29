package com.pennywiseai.tracker.domain.spending

import com.pennywiseai.tracker.data.repository.GoalDetail
import com.pennywiseai.tracker.data.repository.GoalRules
import com.pennywiseai.tracker.data.repository.GoalStatus
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

/** What one goal still needs put aside this period, in [currency]. */
data class GoalNeed(val name: String, val currency: String, val amount: BigDecimal)

/** The answer to "can I afford this?" for one price. */
data class Affordability(
    val verdict: Verdict,
    /** What stays free to spend after paying; below zero when over the budget or short. */
    val left: BigDecimal,
    /** Even daily share of [left]; null when nothing is left. */
    val perDay: BigDecimal?,
    /** How far the price goes past the bank balance less bills; zero when it fits. */
    val short: BigDecimal,
    /** What the goals still need this period, when paying this doesn't leave enough for them; else null. */
    val goalsMissed: BigDecimal?,
) {
    enum class Verdict { YES, TIGHT, OVER_BUDGET, NO }
}

/**
 * Whether [price], paid today, fits in what's safe to spend. [price] and [goalsNeed]
 * are in this figure's own currency. Money put into goals isn't spending, so goals are
 * held against the balance, never the budget.
 */
fun SafeToSpend.afford(price: BigDecimal, goalsNeed: BigDecimal): Affordability {
    val cash = balance - bills - price
    val left = amount - price
    val goalsMissed = goalsNeed.takeIf { it.signum() > 0 && cash.signum() >= 0 && cash < it }
    return Affordability(
        verdict = when {
            cash.signum() < 0 -> Affordability.Verdict.NO
            left.signum() < 0 -> Affordability.Verdict.OVER_BUDGET
            // More than half of what's free gone on one thing, or a goal goes without.
            goalsMissed != null || left < price -> Affordability.Verdict.TIGHT
            else -> Affordability.Verdict.YES
        },
        left = left,
        perDay = left.takeIf { it.signum() > 0 }?.divide(BigDecimal(days), 0, RoundingMode.DOWN),
        short = cash.negate().max(BigDecimal.ZERO),
        goalsMissed = goalsMissed,
    )
}

/**
 * What each goal in progress on [today] still needs, from [periodStart], to its even
 * monthly share: the share as it stood when the period began, less what went in since.
 * Money taken back out isn't owed again at once: it only raises the share. Goals already
 * given their share this period are left out. A deposit dated ahead isn't put aside yet.
 */
fun goalNeeds(goals: List<GoalDetail>, periodStart: LocalDate, today: LocalDate): List<GoalNeed> = goals.mapNotNull { (current, contributions) ->
    val made = contributions.filter { !it.date.isAfter(today) }
    val progress = GoalRules.progress(current.goal, made, today)
    if (progress.status != GoalStatus.IN_PROGRESS) return@mapNotNull null
    val goal = progress.goal
    val paid = made.filter { !it.date.isBefore(periodStart) }
        .fold(BigDecimal.ZERO) { sum, c -> sum + c.amount }.max(BigDecimal.ZERO)
    val months = GoalRules.monthsLeft(periodStart, goal.dueDate)
    val share = (progress.left + paid).divide(BigDecimal(months), 0, RoundingMode.UP)
    (share - paid).min(progress.left).takeIf { it.signum() > 0 }?.let { GoalNeed(goal.name, goal.currency, it) }
}
