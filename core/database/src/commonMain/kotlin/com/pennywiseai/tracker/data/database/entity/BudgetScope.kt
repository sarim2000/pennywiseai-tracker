package com.pennywiseai.tracker.data.database.entity

import kotlinx.serialization.Serializable

/**
 * Where a budget counts spending from (#1750, #1695): everywhere (both null), one profile, or
 * some accounts and cards, by their `"${bankName}_${accountLast4}"` keys. No keys at all counts
 * nothing: a limited budget never widens to every account.
 */
@Serializable
data class BudgetScope(val profileId: Long? = null, val accountKeys: Set<String>? = null) {
    val isLimited: Boolean get() = profileId != null || accountKeys != null

    /**
     * For a restore, with this phone's id for the profile. One that didn't come back leaves the
     * budget counting nothing, and saying so, rather than every account or a stranger's profile.
     */
    fun remapped(resolveProfileId: (Long?) -> Long?): BudgetScope = when (profileId) {
        null -> this
        else -> resolveProfileId(profileId)?.let { copy(profileId = it) } ?: BudgetScope(accountKeys = accountKeys.orEmpty())
    }
}
