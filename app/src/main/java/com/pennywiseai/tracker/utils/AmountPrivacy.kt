package com.pennywiseai.tracker.utils

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The app-wide "hide amounts" switch: the Home eye (and the shake gesture) flip
 * [UserPreferencesRepository.isAmountHiddenEverywhere][com.pennywiseai.tracker.data.preferences.UserPreferencesRepository.isAmountHiddenEverywhere],
 * and [com.pennywiseai.tracker.PennyWiseApplication] mirrors it here. It's off
 * until the user chooses to hide; Home's own default-hidden cards don't use it.
 *
 * [CurrencyFormatter.formatCurrency] reads [hidden], so every screen that formats
 * money shows [MASK] while it's on. It's snapshot state, so any composable that
 * formatted an amount recomposes when it flips: no per-screen plumbing.
 */
object AmountPrivacy {
    const val MASK = "••••"
    const val INACTIVITY_TIMEOUT_MS = 15_000L

    var hidden by mutableStateOf(false)

    /** False until the saved value has been read, so the splash can wait and no amount flashes. */
    @Volatile
    var loaded = false

    /**
     * Whether income amounts specifically have been unlocked via biometric/device credential
     * for the current app session.
     */
    var incomeUnlocked by mutableStateOf(false)

    /**
     * Whether Data & Backup management has been unlocked via authentication in this session.
     */
    var dataUnlocked by mutableStateOf(false)

    var backgroundedAt: Long = 0L

    fun onAppBackgrounded(now: Long = System.currentTimeMillis()) {
        backgroundedAt = now
    }

    fun onAppForegrounded(now: Long = System.currentTimeMillis()) {
        if (backgroundedAt > 0L && (now - backgroundedAt >= INACTIVITY_TIMEOUT_MS || now < backgroundedAt)) {
            incomeUnlocked = false
            dataUnlocked = false
        }
        backgroundedAt = 0L
    }

    /**
     * Returns true if income amounts should currently be masked.
     * Takes effect if [isSettingEnabled] is true AND income has not been unlocked in this session.
     */
    fun shouldMaskIncome(isSettingEnabled: Boolean): Boolean =
        hidden || (isSettingEnabled && !incomeUnlocked)

    /**
     * Returns true if Data & Backup management must be locked.
     * Locked if sensitive info is masked (hidden everywhere, or income lock is active and not unlocked),
     * OR if dataUnlocked is false (authentication is always required for Data & Backup even if income lock is off).
     */
    fun isDataProtectedAndLocked(isIncomeHiddenByDefault: Boolean): Boolean {
        if (hidden || (isIncomeHiddenByDefault && !incomeUnlocked)) return true
        return !dataUnlocked
    }

    fun unlockAll() {
        hidden = false
        incomeUnlocked = true
        dataUnlocked = true
    }

    fun lockAll() {
        incomeUnlocked = false
        dataUnlocked = false
    }
}
