package com.pennywiseai.tracker.presentation.goals

import com.pennywiseai.shared.domain.money.MinorUnits
import com.pennywiseai.tracker.data.database.entity.GoalContributionEntity
import com.pennywiseai.tracker.data.database.entity.GoalEntity
import com.pennywiseai.tracker.data.repository.GoalProgress
import com.pennywiseai.tracker.data.repository.GoalRules
import com.pennywiseai.tracker.domain.goals.toAmountIn
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

/**
 * A manual converted amount may be left empty (convert automatically), but text that isn't a
 * positive amount in [currency] must block Save: read as null it would mean "convert for me".
 */
fun isManualAmountOk(text: String, currency: String): Boolean =
    text.isEmpty() || text.toAmountIn(currency)?.let { it.signum() > 0 } == true

/** Why an Add money / Take out / contribution edit didn't save. */
enum class MoneyError { AMOUNT_INVALID, MORE_THAN_SAVED, MORE_THAN_LEFT, NO_RATE, FAILED }

/**
 * Checks an Add money / Take out amount, already in the goal's currency.
 * A withdrawal can't take out more than is saved.
 */
fun validateMovement(amount: BigDecimal?, isWithdrawal: Boolean, saved: BigDecimal): MoneyError? = when {
    amount == null || amount.signum() <= 0 -> MoneyError.AMOUNT_INVALID
    isWithdrawal && amount > saved -> MoneyError.MORE_THAN_SAVED
    else -> null
}

/**
 * Applies an edit to a stored contribution. [newAbs] is the positive amount in
 * the goal's currency; the stored sign is kept so a withdrawal stays one. A
 * withdrawal can grow by at most what's saved. When the amount changes, a typed
 * foreign original is dropped (the user now states the goal-currency amount),
 * while a transaction share is scaled by the same ratio so it still fits.
 */
fun editContribution(
    existing: GoalContributionEntity,
    newAbs: BigDecimal?,
    date: LocalDate,
    note: String,
    saved: BigDecimal,
): Result<GoalContributionEntity> {
    val isWithdrawal = existing.amount.signum() < 0
    val oldAbs = existing.amount.abs()
    validateMovement(newAbs, isWithdrawal, saved + oldAbs)?.let { return Result.failure(MoneyException(it)) }
    newAbs!!
    val signed = if (isWithdrawal) newAbs.negate() else newAbs
    val changed = newAbs.compareTo(oldAbs) != 0
    val (origAmount, origCurrency) = when {
        !changed || existing.originalAmount == null -> existing.originalAmount to existing.originalCurrency
        existing.transactionId == null -> null to null
        else -> existing.originalAmount.multiply(newAbs)
            .divide(oldAbs, existing.originalCurrency?.let(MinorUnits::digits) ?: 2, RoundingMode.HALF_UP) to existing.originalCurrency
    }
    return Result.success(
        existing.copy(amount = signed, date = date, note = note, originalAmount = origAmount, originalCurrency = origCurrency)
    )
}

class MoneyException(val error: MoneyError) : IllegalArgumentException(error.name)

/** A transaction share to put toward a goal: [amount] in the goal's currency, plus the share itself when converted. */
data class GoalShare(val amount: BigDecimal, val originalAmount: BigDecimal?, val originalCurrency: String?)

/**
 * Add to goal: [share] is typed in the transaction's currency and must fit in
 * what's [left] of it. Another goal currency is converted with [convert]; with
 * no rate the user's [manual] amount (in the goal's currency) is used, and
 * without that it fails with [MoneyError.NO_RATE] so the sheet can ask.
 */
suspend fun shareForGoal(
    share: BigDecimal?,
    left: BigDecimal,
    transactionCurrency: String,
    goalCurrency: String,
    manual: BigDecimal?,
    convert: suspend (BigDecimal) -> BigDecimal?,
): Result<GoalShare> {
    if (share == null || share.signum() <= 0) return Result.failure(MoneyException(MoneyError.AMOUNT_INVALID))
    if (share > left) return Result.failure(MoneyException(MoneyError.MORE_THAN_LEFT))
    // Exact match, as GoalRepository compares: a share is only stored when the currencies differ.
    if (transactionCurrency == goalCurrency) return Result.success(GoalShare(share, null, null))
    val converted = manual ?: convert(share) ?: return Result.failure(MoneyException(MoneyError.NO_RATE))
    if (converted.signum() <= 0) return Result.failure(MoneyException(MoneyError.AMOUNT_INVALID))
    return Result.success(GoalShare(converted, share, transactionCurrency))
}
