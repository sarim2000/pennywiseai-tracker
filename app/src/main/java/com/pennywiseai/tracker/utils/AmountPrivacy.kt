package com.pennywiseai.tracker.utils

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The app-wide "hide amounts" switch: the eyes, the Settings switch and the shake flip
 * [UserPreferencesRepository.isAmountHiddenEverywhere][com.pennywiseai.tracker.data.preferences.UserPreferencesRepository.isAmountHiddenEverywhere],
 * and [com.pennywiseai.tracker.PennyWiseApplication] mirrors it here. It's off
 * until the user chooses to hide, except on Home: [homeHidden].
 *
 * [CurrencyFormatter.formatCurrency] reads [hidden], so every screen that formats
 * money shows [MASK] while it's on. It's snapshot state, so any composable that
 * formatted an amount recomposes when it flips: no per-screen plumbing.
 */
object AmountPrivacy {
    const val MASK = "••••"

    private var hiddenEverywhere by mutableStateOf(false)

    /**
     * Home is on screen with its eye closed. Before any saved choice Home is hidden and
     * the rest of the app isn't (#1077); this makes that all of Home, not just its hero.
     */
    var homeHidden by mutableStateOf(false)

    /** Whether amounts on screen are masked. Setting it mirrors the saved choice; Home's default still applies on Home. */
    var hidden: Boolean
        get() = hiddenEverywhere || homeHidden
        set(value) {
            hiddenEverywhere = value
        }

    /** False until the saved value has been read, so the splash can wait and no amount flashes. */
    @Volatile
    var loaded = false
}
