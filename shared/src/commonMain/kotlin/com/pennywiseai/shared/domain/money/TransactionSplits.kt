package com.pennywiseai.shared.domain.money

import com.pennywiseai.shared.data.model.SharedTransactionSplit

/**
 * What a split must be: two or more parts, each in its own category, each above zero, adding up to
 * the transaction's amount exactly in minor units (10.005 JOD is 10005, so 3.001 + 7.004 splits it
 * and 3.001 + 7.003 does not). No list at all is no split.
 */
object TransactionSplits {

    /**
     * Why [parts] can't split [parentAmountMinor], or null when they can (or when [parts] is empty).
     * Each English message is also its key in iosApp's Localizable.xcstrings: reword both together.
     */
    fun problem(parentAmountMinor: Long, parts: List<SharedTransactionSplit>): String? {
        if (parts.isEmpty()) return null
        if (parts.size < 2) return "A split needs at least two parts."
        if (parts.any { it.category.isBlank() }) return "Each part needs a category."
        // One line per category: a category's figure is its part, and a list filtered to it shows it once.
        if (parts.map { it.category.trim().lowercase() }.toSet().size != parts.size) return "Each category can be used once."
        if (parts.any { it.amountMinor <= 0 }) return "Each part needs an amount above zero."
        var sum = 0L
        for (part in parts) {
            // Each part is positive, so only an upward overflow is possible.
            if (part.amountMinor > Long.MAX_VALUE - sum) return "The parts must add up to the transaction's amount."
            sum += part.amountMinor
        }
        return if (sum == parentAmountMinor) null else "The parts must add up to the transaction's amount."
    }
}

/** A split that [TransactionSplits.problem] refuses; nothing was written. */
class InvalidSplitException(message: String) : IllegalArgumentException(message)

/** A split transaction's amount or currency can't change under its parts: they would stop adding up. */
class SplitParentChangeException :
    IllegalStateException("This transaction is split across categories. Remove the split before changing its amount or currency.")
