package com.pennywiseai.tracker.widget

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pennywiseai.tracker.data.preferences.blankOnCorruption
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.math.BigDecimal

private val Context.recentTransactionsWidgetDataStore by preferencesDataStore(name = "widget_recent_transactions", corruptionHandler = blankOnCorruption)

object RecentTransactionsWidgetDataStore {

    private const val MAX_ITEMS = 10

    private val TOTAL_SPENT = stringPreferencesKey("total_spent")
    private val TODAY_SPENT = stringPreferencesKey("today_spent")
    private val CURRENCY = stringPreferencesKey("currency")
    private val COUNT = intPreferencesKey("count")

    private fun titleKey(index: Int) = stringPreferencesKey("tx_title_$index")
    private fun subtitleKey(index: Int) = stringPreferencesKey("tx_subtitle_$index")
    private fun amountKey(index: Int) = stringPreferencesKey("tx_amount_$index")
    private fun currencyKey(index: Int) = stringPreferencesKey("tx_currency_$index")
    private fun typeKey(index: Int) = stringPreferencesKey("tx_type_$index")
    private fun idKey(index: Int) = longPreferencesKey("tx_id_$index")
    private fun needsCategoryKey(index: Int) = booleanPreferencesKey("tx_needs_category_$index")
    private fun badgeKey(index: Int) = stringPreferencesKey("tx_badge_$index")
    private fun colorKey(index: Int) = longPreferencesKey("tx_color_$index")
    private fun brandKey(index: Int) = stringPreferencesKey("tx_brand_$index")
    private fun categoryIconKey(index: Int) = stringPreferencesKey("tx_category_icon_$index")
    private fun builtinKey(index: Int) = stringPreferencesKey("tx_builtin_$index")
    private fun splitKey(index: Int) = booleanPreferencesKey("tx_split_$index")
    private fun cornerKey(index: Int) = stringPreferencesKey("tx_corner_$index")

    fun getData(context: Context): Flow<RecentTransactionsWidgetData> {
        return context.recentTransactionsWidgetDataStore.data.map { prefs ->
            val count = (prefs[COUNT] ?: 0).coerceIn(0, MAX_ITEMS)
            val items = (0 until count).mapNotNull { index ->
                val title = prefs[titleKey(index)] ?: return@mapNotNull null
                val subtitle = prefs[subtitleKey(index)] ?: ""
                val amount = prefs[amountKey(index)]?.toBigDecimalOrNull() ?: BigDecimal.ZERO
                val currency = prefs[currencyKey(index)] ?: prefs[CURRENCY].orEmpty()
                val type = prefs[typeKey(index)]
                    ?.let { com.pennywiseai.tracker.data.database.entity.TransactionType.valueOf(it) }
                    ?: com.pennywiseai.tracker.data.database.entity.TransactionType.EXPENSE
                RecentTransactionItem(
                    title = title,
                    subtitle = subtitle,
                    amount = amount,
                    currency = currency,
                    transactionType = type,
                    transactionId = prefs[idKey(index)],
                    needsCategory = prefs[needsCategoryKey(index)] ?: false,
                    badge = prefs[badgeKey(index)] ?: "",
                    colorArgb = prefs[colorKey(index)] ?: 0,
                    brand = prefs[brandKey(index)].orEmpty(),
                    categoryIcon = prefs[categoryIconKey(index)].orEmpty(),
                    builtinKey = prefs[builtinKey(index)].orEmpty(),
                    split = prefs[splitKey(index)] ?: false,
                    corner = prefs[cornerKey(index)].orEmpty()
                )
            }

            RecentTransactionsWidgetData(
                totalSpent = prefs[TOTAL_SPENT]?.toBigDecimalOrNull() ?: BigDecimal.ZERO,
                todaySpent = prefs[TODAY_SPENT]?.toBigDecimalOrNull() ?: BigDecimal.ZERO,
                currency = prefs[CURRENCY] ?: prefs[currencyKey(0)].orEmpty(),
                transactions = items
            )
        }
            // A failed read (corrupt file, unknown enum) shows the empty widget
            // instead of killing the Glance session.
            .catch { emit(RecentTransactionsWidgetData()) }
    }

    suspend fun update(context: Context, data: RecentTransactionsWidgetData) {
        context.recentTransactionsWidgetDataStore.edit { prefs ->
            prefs[TOTAL_SPENT] = data.totalSpent.toPlainString()
            prefs[TODAY_SPENT] = data.todaySpent.toPlainString()
            prefs[CURRENCY] = data.currency

            // Clear previous entries
            for (index in 0 until MAX_ITEMS) {
                prefs.remove(titleKey(index))
                prefs.remove(subtitleKey(index))
                prefs.remove(amountKey(index))
                prefs.remove(currencyKey(index))
                prefs.remove(typeKey(index))
                prefs.remove(idKey(index))
                prefs.remove(needsCategoryKey(index))
                prefs.remove(badgeKey(index))
                prefs.remove(colorKey(index))
                prefs.remove(brandKey(index))
                prefs.remove(categoryIconKey(index))
                prefs.remove(builtinKey(index))
                prefs.remove(splitKey(index))
                prefs.remove(cornerKey(index))
            }

            val limitedItems = data.transactions.take(MAX_ITEMS)
            prefs[COUNT] = limitedItems.size

            limitedItems.forEachIndexed { index, item ->
                prefs[titleKey(index)] = item.title
                prefs[subtitleKey(index)] = item.subtitle
                prefs[amountKey(index)] = item.amount.toPlainString()
                prefs[currencyKey(index)] = item.currency
                prefs[typeKey(index)] = item.transactionType.name
                item.transactionId?.let { prefs[idKey(index)] = it }
                prefs[needsCategoryKey(index)] = item.needsCategory
                prefs[badgeKey(index)] = item.badge
                prefs[colorKey(index)] = item.colorArgb
                prefs[brandKey(index)] = item.brand
                prefs[categoryIconKey(index)] = item.categoryIcon
                prefs[builtinKey(index)] = item.builtinKey
                prefs[splitKey(index)] = item.split
                prefs[cornerKey(index)] = item.corner
            }
        }
    }

    suspend fun clear(context: Context) {
        context.recentTransactionsWidgetDataStore.edit { prefs ->
            prefs.clear()
        }
    }
}
