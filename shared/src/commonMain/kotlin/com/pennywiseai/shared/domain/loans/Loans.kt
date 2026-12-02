package com.pennywiseai.shared.domain.loans

/**
 * What a loan and its payments must be. A loan is in one currency, and every payment on it is in
 * that currency: a payment in another one is refused, never converted or added. Left = the amount
 * minus every payment; it never goes below zero, and the loan is settled when it is zero.
 *
 * A loan and its payments are tracking only. They are not transactions, so they move no account
 * balance and no spending or income figure: getting 20 back on a loan of 50 is not income.
 */
object Loans {
    /** Owed to me: I lent the money. */
    const val LENT = "LENT"

    /** I owe: I borrowed the money. */
    const val BORROWED = "BORROWED"

    /** Why a loan can't be saved like this, or null when it can. */
    fun loanProblem(personName: String, direction: String, amountMinor: Long, currency: String): String? = when {
        personName.isBlank() -> "Say who the loan is with."
        direction != LENT && direction != BORROWED -> "Say whether you lent or borrowed the money."
        currency.trim().length != 3 -> "Currency must be a 3-letter code."
        amountMinor <= 0 -> "The amount must be above zero."
        else -> null
    }

    /** Why [amountMinor] in [currency] can't be paid on a loan in [loanCurrency], or null when it can. */
    fun paymentProblem(loanCurrency: String, amountMinor: Long, currency: String): String? = when {
        !currency.trim().equals(loanCurrency.trim(), ignoreCase = true) ->
            "This loan is in ${loanCurrency.uppercase()}. Record the payment in ${loanCurrency.uppercase()}, not ${currency.trim().uppercase()}."
        amountMinor <= 0 -> "Enter an amount above zero."
        else -> null
    }

    /** What is left: [amountMinor] minus every payment. Null if the sum overflows. */
    fun remainingMinor(amountMinor: Long, paymentsMinor: List<Long>): Long? {
        var left = amountMinor
        for (payment in paymentsMinor) {
            val next = left - payment
            // Overflow only when the two have different signs and the result's sign differs from left's.
            if ((left xor payment) and (left xor next) < 0) return null
            left = next
        }
        return left
    }

    /** Why a loan can't have [remainingMinor] left (from [remainingMinor]'s sum), or null when it can. */
    fun remainingProblem(remainingMinor: Long?): String? = when {
        remainingMinor == null -> "That amount is too large."
        remainingMinor < 0 -> "That's more than is left on this loan."
        else -> null
    }
}

/** A loan or payment [Loans] refuses, or one that is gone; nothing was written. */
class InvalidLoanException(message: String) : IllegalArgumentException(message)
