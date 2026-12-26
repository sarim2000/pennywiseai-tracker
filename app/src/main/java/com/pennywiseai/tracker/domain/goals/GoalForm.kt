package com.pennywiseai.tracker.domain.goals

import com.pennywiseai.shared.domain.money.MinorUnits
import com.pennywiseai.tracker.data.database.entity.GoalContributionEntity
import com.pennywiseai.tracker.data.database.entity.GoalEntity
import com.pennywiseai.tracker.data.repository.GoalRules
import java.math.BigDecimal
import java.time.LocalDate

/** The goal editor's default swatch (the sixth preset colour); shared by the screen and AI access. */
const val DEFAULT_GOAL_COLOR = "#1E88E5"

/**
 * The typed amount, or null when it isn't a number or has more decimals than [currency] allows
 * ("1.235" typed as JOD, then the currency switched to USD: the text survives the switch).
 */
fun String.toAmountIn(currency: String): BigDecimal? =
    toBigDecimalOrNull()?.takeIf { it.stripTrailingZeros().scale() <= MinorUnits.digits(currency) }

/** Inline validation problems; the screen maps each to a string. */
enum class GoalFieldError { NAME_BLANK, TARGET_INVALID, DUE_NOT_AFTER_TODAY, ALREADY_SAVED_INVALID }

/**
 * The create/edit goal form as typed. Pure, so the live "per month" helper and
 * validation are unit-testable without a ViewModel.
 */
data class GoalForm(
    val name: String = "",
    val target: String = "",
    val currency: String = "INR",
    val dueDate: LocalDate? = null,
    val color: String = "#1565C0",
    val alreadySaved: String = "",
    /** Null for all profiles. */
    val profileId: Long? = null,
) {
    val targetAmount: BigDecimal? get() = target.toAmountIn(currency)?.takeIf { it.signum() > 0 }
    val alreadySavedAmount: BigDecimal? get() =
        if (alreadySaved.isBlank()) BigDecimal.ZERO else alreadySaved.toAmountIn(currency)?.takeIf { it.signum() >= 0 }

    /**
     * Field errors. [original] is the stored goal when editing: its due date may
     * stay in the past (a Missed goal), only a *changed* date must be after today.
     */
    fun errors(today: LocalDate, original: GoalEntity?): Set<GoalFieldError> = buildSet {
        if (name.isBlank()) add(GoalFieldError.NAME_BLANK)
        if (targetAmount == null) add(GoalFieldError.TARGET_INVALID)
        val due = dueDate
        if (due == null || (!due.isAfter(today) && due != original?.dueDate)) add(GoalFieldError.DUE_NOT_AFTER_TODAY)
        if (original == null && alreadySavedAmount == null) add(GoalFieldError.ALREADY_SAVED_INVALID)
    }

    /**
     * "Save X a month to make it", from [GoalRules] so it matches the card.
     * Null until target and due date are valid, or when nothing is left to save.
     */
    fun perMonth(today: LocalDate, original: GoalEntity?, contributions: List<GoalContributionEntity>): BigDecimal? {
        val target = targetAmount ?: return null
        val due = dueDate ?: return null
        val draft = (original ?: GoalEntity(createdAt = today.atStartOfDay())).copy(
            targetAmount = target,
            dueDate = due,
            currency = currency,
            alreadySaved = if (original == null) alreadySavedAmount ?: return null else original.alreadySaved,
            isArchived = false,
        )
        val progress = GoalRules.progress(draft, contributions, today)
        return progress.monthlyDisplay().takeIf { progress.left.signum() > 0 }
    }

    companion object {
        fun from(goal: GoalEntity) = GoalForm(
            name = goal.name,
            target = goal.targetAmount.stripTrailingZeros().toPlainString(),
            currency = goal.currency,
            dueDate = goal.dueDate,
            color = goal.color,
            profileId = goal.profileId,
        )
    }
}
