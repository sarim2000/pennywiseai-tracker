package com.pennywiseai.tracker.presentation.analytics

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.pennywiseai.tracker.ui.icons.CategoryMapping
import com.pennywiseai.tracker.ui.icons.categoryLabel
import com.pennywiseai.tracker.utils.CurrencyFormatter

/**
 * "Where it went" by category: one segmented row per category, its share bar
 * in the category's own colour and as long as its share of the total.
 */
@Composable
fun CategoryBreakdownCard(
    categories: List<CategoryData>,
    currency: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onCategoryClick: (CategoryData) -> Unit = {}
) {
    ExpandableGroupedList(items = categories, modifier = modifier, enabled = enabled) { category, position ->
        ShareRow(
            position = position,
            title = categoryLabel(category.name),
            amount = CurrencyFormatter.formatCurrency(category.amount, currency),
            share = category.percentage,
            // The user's colour for the category, else the built-in palette (#586).
            barColor = CategoryMapping.colorFor(category.name, category.color),
            onClick = if (enabled) ({ onCategoryClick(category) }) else null,
            leading = { CategoryBadge(category.name, category.color) }
        )
    }
}
