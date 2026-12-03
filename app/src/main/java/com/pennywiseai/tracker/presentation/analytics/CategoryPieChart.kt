package com.pennywiseai.tracker.presentation.analytics

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.animations.rememberAnimationsEnabled
import com.pennywiseai.tracker.ui.components.CategoryIcon
import com.pennywiseai.tracker.ui.components.ChartReadoutAction
import com.pennywiseai.tracker.ui.icons.CategoryMapping
import com.pennywiseai.tracker.ui.icons.categoryLabel
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.GRAPHIC_CONTRAST
import com.pennywiseai.tracker.ui.theme.readableOn

/**
 * "Where it went" by category as a donut. A slice or its legend row selects the category in
 * place ([selectedCategory], hoisted to the screen); the readout opens its [onDetails] sheet
 * or applies [onFocus] when browsing all categories.
 */
@Composable
fun CategoryPieChart(
    categories: List<CategoryData>,
    currency: String,
    selectedCategory: String?,
    onSelect: (String?) -> Unit,
    onDetails: (CategoryData) -> Unit,
    onSeeTransactions: (CategoryData) -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    onFocus: ((CategoryData) -> Unit)? = null
) {
    if (categories.none { it.amount.signum() > 0 }) return

    val byName = categories.associateBy { it.name }
    val slices = categories.map { category ->
        DonutSlice(
            key = category.name,
            label = categoryLabel(category.name),
            amount = category.amount,
            percentage = category.percentage,
            color = CategoryMapping.colorFor(category.name, category.color),
            selectable = category.amount.signum() > 0
        )
    }
    val details = stringResource(R.string.chart_selection_details)
    val seeTransactions = stringResource(R.string.chart_selection_see_transactions)
    val focusLabel = stringResource(R.string.insights_category_focus)
    SelectableDonut(
        slices = slices,
        currency = currency,
        selectedKey = selectedCategory,
        onSelect = onSelect,
        summaryRes = R.string.analytics_pie_summary_category,
        primaryAction = { slice -> byName[slice.key]?.let { ChartReadoutAction(details) { onDetails(it) } } },
        secondaryAction = { slice ->
            byName[slice.key]?.let { category ->
                if (onFocus != null) ChartReadoutAction(focusLabel) { onFocus(category) }
                else ChartReadoutAction(seeTransactions) { onSeeTransactions(category) }
            }
        },
        centreBadge = { slice -> CategoryBadge(slice.key, byName[slice.key]?.color) },
        legendMarker = { slice, rowFill -> CategoryLegendMarker(slice, rowFill) },
        modifier = modifier,
        active = active
    )
}

/**
 * Reveals the donut clockwise from 12 o'clock when the chart appears (first show, list ->
 * chart). Only the drawing is clipped: slices keep their shares and stay tappable, the
 * legend doesn't move. Saveable, so refreshing a chart on screen, rotation or scrolling
 * back doesn't replay it; "Remove animations" draws it whole.
 */
@Composable
internal fun Modifier.sweepIn(): Modifier {
    val animate = rememberAnimationsEnabled()
    var played by rememberSaveable { mutableStateOf(!animate) }
    val sweep = remember { Animatable(if (played) 1f else 0f) }
    val wedge = remember { Path() }
    // Slow: the sweep plays under the list->chart fade, and a faster one is over before it reads.
    val spec = MaterialTheme.motionScheme.slowEffectsSpec<Float>()
    LaunchedEffect(Unit) {
        sweep.animateTo(1f, spec)
        played = true
    }
    return drawWithContent {
        val fraction = sweep.value
        if (fraction >= 1f) return@drawWithContent drawContent()
        wedge.reset()
        wedge.moveTo(center.x, center.y)
        wedge.arcTo(Rect(center, size.maxDimension), -90f, 360f * fraction, forceMoveTo = false)
        wedge.close()
        clipPath(wedge) { this@drawWithContent.drawContent() }
    }
}

/**
 * The category's own icon rather than a bare swatch (#827), in a disc of the slice colour
 * so the row still maps to the chart. The disc carries the colour rather than the glyph,
 * because a custom emoji (#760) can't be tinted and would otherwise leave the row with no
 * slice marker at all. Same treatment as the category list below the chart.
 */
@Composable
private fun CategoryLegendMarker(slice: DonutSlice, rowFill: Color) {
    val wash = slice.color.copy(alpha = 0.18f)
    Box(
        modifier = Modifier
            .size(Dimensions.Icon.medium)
            .clip(CircleShape)
            .background(wash),
        contentAlignment = Alignment.Center
    ) {
        CategoryIcon(
            category = slice.key,
            size = Dimensions.Icon.small,
            // Checked on the row it sits on: a selected row's secondaryContainer isn't neutral.
            tint = slice.color.readableOn(listOf(wash.compositeOver(rowFill)), GRAPHIC_CONTRAST),
            modifier = Modifier.clearAndSetSemantics {}
        )
    }
}
