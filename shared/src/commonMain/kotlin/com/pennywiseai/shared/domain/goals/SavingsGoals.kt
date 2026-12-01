package com.pennywiseai.shared.domain.goals

/**
 * What a savings goal and its contributions must be. A goal is in one currency, and everything
 * put toward it is in that currency: a contribution in another one is refused, never converted
 * or added. Saved = the amount already set aside + every contribution (a withdrawal is a
 * negative one), and it never goes below zero.
 */
object SavingsGoals {

    /** Why a goal can't be saved like this, or null when it can. */
    fun goalProblem(name: String, targetMinor: Long, currency: String, alreadySavedMinor: Long): String? = when {
        name.isBlank() -> "Give the goal a name."
        currency.trim().let { code -> code.length != 3 || !code.all { it in 'A'..'Z' || it in 'a'..'z' } } ->
            "Currency must be a 3-letter code."
        targetMinor <= 0 -> "The target must be above zero."
        alreadySavedMinor < 0 -> "The amount already saved can't be below zero."
        else -> null
    }

    /** Why [amountMinor] in [currency] can't go toward a goal in [goalCurrency], or null when it can. */
    fun contributionProblem(goalCurrency: String, amountMinor: Long, currency: String): String? = when {
        !currency.trim().equals(goalCurrency.trim(), ignoreCase = true) ->
            "This goal is in ${goalCurrency.uppercase()}. Add money in ${goalCurrency.uppercase()}, not ${currency.trim().uppercase()}."
        amountMinor == 0L -> "Enter an amount."
        else -> null
    }

    /** What is saved: [alreadySavedMinor] plus every contribution. Null if the sum overflows. */
    fun savedMinor(alreadySavedMinor: Long, contributionsMinor: List<Long>): Long? {
        var sum = alreadySavedMinor
        for (amount in contributionsMinor) {
            val next = sum + amount
            // Overflow only when both have the same sign and the result's sign differs.
            if ((sum xor next) and (amount xor next) < 0) return null
            sum = next
        }
        return sum
    }

    /** Why a goal can't hold [savedMinor] (from [savedMinor]'s sum), or null when it can. */
    fun savedProblem(savedMinor: Long?): String? = when {
        savedMinor == null -> "That amount is too large."
        savedMinor < 0 -> "A goal can't have less than nothing saved."
        else -> null
    }

    /** How far [savedMinor] is toward [targetMinor], from 0 to 1 (a goal saved past its target is 1). */
    fun fraction(savedMinor: Long, targetMinor: Long): Double = when {
        targetMinor <= 0 -> 0.0
        savedMinor >= targetMinor -> 1.0
        savedMinor <= 0 -> 0.0
        else -> savedMinor.toDouble() / targetMinor.toDouble()
    }
}

/** A goal or contribution [SavingsGoals] refuses, or one that is gone; nothing was written. */
class InvalidGoalException(message: String) : IllegalArgumentException(message)
