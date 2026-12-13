package com.pennywiseai.tracker.data.preferences

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Stores the set of accounts marked as "Tracking-Only" (e.g. Gift Cards, Reimbursement cards).
 * Transactions on these accounts are tracked and recorded (e.g. via SMS or manual input),
 * but the accounts and their transactions are excluded from spending totals, analytics,
 * home balance cards, account filter chips, and manual transaction addition dropdowns.
 */
@Singleton
class TrackingOnlyAccountsStore @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    init {
        // Automatic one-time migration from previous "non_expenditure_accounts" key
        val legacy = prefs.getStringSet(LEGACY_KEY, null)
        if (!legacy.isNullOrEmpty() && !prefs.contains(KEY)) {
            prefs.edit().putStringSet(KEY, legacy).remove(LEGACY_KEY).apply()
        }
    }

    fun keys(): Set<String> = prefs.getStringSet(KEY, emptySet()) ?: emptySet()

    val keysFlow: Flow<Set<String>> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changedKey ->
            if (changedKey == KEY || changedKey == null) trySend(keys())
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        trySend(keys())
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    fun replaceAll(keys: Set<String>) {
        prefs.edit().putStringSet(KEY, keys).apply()
        com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
    }

    fun isTrackingOnly(bankName: String?, vararg accountLast4: String?): Boolean {
        if (bankName.isNullOrBlank()) return false
        val currentKeys = keys()
        return accountLast4.any { it != null && currentKeys.contains(keyFor(bankName, it)) }
    }

    companion object {
        private const val PREFS_NAME = "account_prefs"
        private const val KEY = "tracking_only_accounts"
        private const val LEGACY_KEY = "non_expenditure_accounts"

        fun keyFor(bankName: String, accountLast4: String): String =
            "${bankName}_$accountLast4"
    }
}
