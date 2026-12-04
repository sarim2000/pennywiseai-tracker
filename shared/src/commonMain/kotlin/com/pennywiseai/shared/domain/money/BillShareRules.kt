package com.pennywiseai.shared.domain.money

object BillShareRules {
    const val MAX_PEOPLE = 5

    fun sourceProblem(transactionType: String, hasCategorySplits: Boolean, amountMinor: Long): String? = when {
        transactionType != "EXPENSE" || amountMinor <= 0 -> "Choose a recorded expense above zero."
        hasCategorySplits -> "Remove the category split before sharing this bill with people."
        else -> null
    }

    fun shareProblem(
        amountMinor: Long,
        availableMinor: Long,
        alreadySharedWithPerson: Boolean,
        people: Int
    ): String? = when {
        alreadySharedWithPerson -> "This person already has a share of the bill."
        people >= MAX_PEOPLE -> "You can share a bill with up to five people."
        amountMinor <= 0 -> "Enter a share above zero."
        amountMinor > availableMinor -> "That share exceeds the bill’s unallocated amount."
        else -> null
    }

    fun newPrincipal(principal: Long, share: Long): Long? =
        if (principal < 0 || share <= 0 || principal > Long.MAX_VALUE - share) null else principal + share

    fun fitsPrincipal(principal: Long, shares: List<Long>): Boolean {
        var remaining = principal
        for (share in shares) {
            if (share <= 0 || share > remaining) return false
            remaining -= share
        }
        return true
    }

    /** Deduction from a bill can never turn gross spending into income. */
    fun personalSpend(grossMinor: Long, othersShareMinor: Long): Long =
        grossMinor.coerceAtLeast(0) - othersShareMinor.coerceIn(0, grossMinor.coerceAtLeast(0))
}
