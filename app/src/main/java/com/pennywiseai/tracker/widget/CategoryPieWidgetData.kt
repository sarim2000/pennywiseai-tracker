package com.pennywiseai.tracker.widget

import com.pennywiseai.tracker.domain.model.TransactionTypeFilter
import kotlinx.serialization.Serializable

/**
 * One slice of the category pie widget. Colors are resolved ARGB ints so
 * rendering needs no theme.
 */
@Serializable
data class CategoryPieSlice(
    val name: String,
    val colorArgb: Long,
    val percent: Float,
    /** The category's glyph ([CategoryGlyphRef]); null for the aggregate "Other" slice and in older snapshots. */
    val icon: String? = null,
    val builtinKey: String? = null
)

/**
 * Snapshot for the category pie widget (#665). Single-currency by
 * construction: the worker picks one currency ([pieCurrency]) and filters
 * to it — a pie mixing ₹ and $ slices would be meaningless.
 * The widget formats [total] and the month itself, so the eye can hide the
 * total and the month follows the app's language.
 */
@Serializable
data class CategoryPieWidgetData(
    /** The cycle's first day, ISO (2026-10-01); blank in snapshots from before it. */
    val cycleStart: String = "",
    val currency: String = "INR",
    /** Plain decimal ("241.198"); blank in snapshots from before it. */
    val total: String = "",
    val slices: List<CategoryPieSlice> = emptyList(),
    /** The list filter that holds the rows the pie counts: Spending when card spend counts, else Expense. */
    val spendingType: String = TransactionTypeFilter.EXPENSE.name,
    /** True when the pie counts only rows written in [currency]; false when unified mode converts every currency into it. */
    val currencyOnly: Boolean = false
) {
    /** False until the worker has written a snapshot, or when it can't be read. */
    val isBuilt: Boolean get() = cycleStart.isNotEmpty() || slices.isNotEmpty()
}
