package com.pennywiseai.tracker.data.preferences

import android.content.Context
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * The order the user dragged their accounts into (#1395), as
 * [IgnoredAccountsStore.keyFor] keys (`"${bankName}_${accountLast4}"`) in the same
 * `account_prefs` file as the ignored accounts. A JSON array, since a string set
 * has no order. Empty = never reordered: every list keeps its default order.
 */
class AccountOrderStore(context: Context) {
    private val prefs = context.getSharedPreferences("account_prefs", Context.MODE_PRIVATE)

    fun keys(): List<String> = decode(prefs.getString(KEY, null))

    fun replaceAll(keys: List<String>) {
        prefs.edit().putString(KEY, Json.encodeToString(serializer, keys.distinct())).apply()
    }

    companion object {
        const val KEY = "account_order"
        private val serializer = ListSerializer(String.serializer())

        internal fun decode(raw: String?): List<String> =
            raw?.let { runCatching { Json.decodeFromString(serializer, it) }.getOrNull() }.orEmpty()

        /**
         * [accounts] with the ones in [order] first, in that order. The rest (accounts
         * added since) follow in their default order, as do keys of accounts that no
         * longer exist, which match nothing. Stable, so splitting the result into banks
         * and cards keeps each group in the user's order.
         */
        fun sorted(accounts: List<AccountBalanceEntity>, order: List<String>): List<AccountBalanceEntity> {
            if (order.isEmpty()) return accounts
            val rank = HashMap<String, Int>()
            order.forEachIndexed { i, key -> rank.putIfAbsent(key, i) }
            return accounts.sortedBy { rank[IgnoredAccountsStore.keyFor(it.bankName, it.accountLast4)] ?: Int.MAX_VALUE }
        }
    }
}
