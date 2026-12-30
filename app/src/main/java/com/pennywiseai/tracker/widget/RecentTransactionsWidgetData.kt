package com.pennywiseai.tracker.widget

import com.pennywiseai.tracker.data.database.entity.TransactionType
import java.math.BigDecimal

data class RecentTransactionItem(
    val title: String,
    val subtitle: String,
    val amount: BigDecimal,
    val currency: String,
    val transactionType: TransactionType,
    /** Null for a snapshot written before rows carried ids; the row then opens the app. */
    val transactionId: Long? = null,
    /** Still in "Others": the row offers a Sort pill. */
    val needsCategory: Boolean = false,
    /** The category's emoji, else its first letter, for the avatar. */
    val badge: String = "",
    /** The category's color; 0 (an old snapshot) draws a neutral avatar. */
    val colorArgb: Long = 0,
    /** The merchant's bundled logo, by its BrandIcons key; blank for none. */
    val brand: String = "",
    /** The category's glyph ([CategoryGlyphRef]); both blank in a snapshot from before them, which keeps [badge]. */
    val categoryIcon: String = "",
    val builtinKey: String = "",
    /** Split across categories. */
    val split: Boolean = false,
    /** The badge on [brand]'s logo, an AvatarCorner name; blank for none. */
    val corner: String = ""
)

data class RecentTransactionsWidgetData(
    val totalSpent: BigDecimal = BigDecimal.ZERO,
    /** Today's share of [totalSpent]; the summary widget shows both. */
    val todaySpent: BigDecimal = BigDecimal.ZERO,
    /** Blank until the worker first writes a snapshot; [totalText] shows a dash for it. */
    val currency: String = "",
    val transactions: List<RecentTransactionItem> = emptyList()
) {
    /** False until the worker has written a snapshot, or when it can't be read. */
    val isBuilt: Boolean get() = currency.isNotEmpty()
}
