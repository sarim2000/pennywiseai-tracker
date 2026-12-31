package com.pennywiseai.tracker.widget

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pennywiseai.tracker.data.preferences.blankOnCorruption
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.math.BigDecimal

private val Context.widgetDataStore by preferencesDataStore(name = "widget_budget_data", corruptionHandler = blankOnCorruption)

object BudgetWidgetDataStore {

    private val TOTAL_SPENT = stringPreferencesKey("total_spent")
    private val TOTAL_LIMIT = stringPreferencesKey("total_limit")
    private val HAS_LIMIT = booleanPreferencesKey("has_limit")
    private val REMAINING = stringPreferencesKey("remaining")
    private val PERCENTAGE_USED = floatPreferencesKey("percentage_used")
    private val DAILY_ALLOWANCE = stringPreferencesKey("daily_allowance")
    private val TOTAL_INCOME = stringPreferencesKey("total_income")
    private val NET_SAVINGS = stringPreferencesKey("net_savings")
    private val SAVINGS_RATE = floatPreferencesKey("savings_rate")
    private val SAVINGS_DELTA = stringPreferencesKey("savings_delta")
    private val CURRENCY = stringPreferencesKey("currency")
    /** Absent when no limit is running: the owl stays Calm. */
    private val OVER_PACE = booleanPreferencesKey("over_pace")
    private val FAST_BUDGET = stringPreferencesKey("fast_budget")

    fun getData(context: Context): Flow<BudgetWidgetData> {
        return context.widgetDataStore.data.map { prefs ->
            val totalLimit = prefs[TOTAL_LIMIT]?.toBigDecimalOrNull() ?: BigDecimal.ZERO
            BudgetWidgetData(
                totalSpent = prefs[TOTAL_SPENT]?.toBigDecimalOrNull() ?: BigDecimal.ZERO,
                totalLimit = totalLimit,
                hasLimit = prefs[HAS_LIMIT] ?: (totalLimit.signum() > 0),
                remaining = prefs[REMAINING]?.toBigDecimalOrNull() ?: BigDecimal.ZERO,
                percentageUsed = prefs[PERCENTAGE_USED] ?: 0f,
                dailyAllowance = prefs[DAILY_ALLOWANCE]?.toBigDecimalOrNull() ?: BigDecimal.ZERO,
                totalIncome = prefs[TOTAL_INCOME]?.toBigDecimalOrNull() ?: BigDecimal.ZERO,
                netSavings = prefs[NET_SAVINGS]?.toBigDecimalOrNull() ?: BigDecimal.ZERO,
                savingsRate = prefs[SAVINGS_RATE] ?: 0f,
                savingsDelta = prefs[SAVINGS_DELTA]?.takeIf { it.isNotBlank() }?.toBigDecimalOrNull(),
                currency = prefs[CURRENCY] ?: "INR",
                overPace = prefs[OVER_PACE],
                fastBudget = prefs[FAST_BUDGET],
                isBuilt = prefs[TOTAL_LIMIT] != null
            )
        }
            // A failed read (corrupt file, unknown enum) shows the empty widget
            // instead of killing the Glance session.
            .catch { emit(BudgetWidgetData()) }
    }

    suspend fun update(context: Context, data: BudgetWidgetData) {
        context.widgetDataStore.edit { prefs ->
            prefs[TOTAL_SPENT] = data.totalSpent.toPlainString()
            prefs[TOTAL_LIMIT] = data.totalLimit.toPlainString()
            prefs[HAS_LIMIT] = data.hasLimit
            prefs[REMAINING] = data.remaining.toPlainString()
            prefs[PERCENTAGE_USED] = data.percentageUsed
            prefs[DAILY_ALLOWANCE] = data.dailyAllowance.toPlainString()
            prefs[TOTAL_INCOME] = data.totalIncome.toPlainString()
            prefs[NET_SAVINGS] = data.netSavings.toPlainString()
            prefs[SAVINGS_RATE] = data.savingsRate
            prefs[SAVINGS_DELTA] = data.savingsDelta?.toPlainString() ?: ""
            prefs[CURRENCY] = data.currency
            data.overPace?.let { prefs[OVER_PACE] = it } ?: prefs.remove(OVER_PACE)
            data.fastBudget?.let { prefs[FAST_BUDGET] = it } ?: prefs.remove(FAST_BUDGET)
        }
    }
}
