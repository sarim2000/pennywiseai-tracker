package com.pennywiseai.tracker.presentation.analytics

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Sell
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.components.ChartReadoutAction
import com.pennywiseai.tracker.ui.theme.Dimensions

/** The "No tag" slice's key: no user tag can be named it, as one can be named "No tag" (#422). */
private const val UNTAGGED_KEY = "\u001Funtagged"

/**
 * "Where it went" by tag as a donut, offered only while no row carries two tags (the shares
 * would sum past 100%). A named tag's slice or legend row selects it in place ([selectedTag],
 * hoisted to the screen) and the readout opens its transactions; "No tag" has no
 * Transactions filter, so its slice and row stay inert.
 */
@Composable
fun TagPieChart(
    tags: List<TagData>,
    currency: String,
    selectedTag: String?,
    onSelect: (String?) -> Unit,
    onSeeTransactions: (TagData) -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = true
) {
    if (tags.none { it.amount.signum() > 0 }) return

    val byName = tags.filterNot { it.isUntagged }.associateBy { it.name }
    val slices = tags.map { tag ->
        DonutSlice(
            key = tag.sliceKey(),
            label = tag.name,
            amount = tag.amount,
            percentage = tag.percentage,
            color = tagColor(tag.name),
            selectable = !tag.isUntagged && tag.amount.signum() > 0
        )
    }
    val seeTransactions = stringResource(R.string.chart_selection_see_transactions)
    SelectableDonut(
        slices = slices,
        currency = currency,
        selectedKey = selectedTag,
        onSelect = onSelect,
        summaryRes = R.string.analytics_pie_summary_tag,
        primaryAction = { slice -> byName[slice.key]?.let { ChartReadoutAction(seeTransactions) { onSeeTransactions(it) } } },
        secondaryAction = { null },
        centreBadge = { slice -> TintBadge(Icons.Default.Sell, slice.color) },
        legendMarker = { slice, rowFill ->
            Box(
                modifier = Modifier
                    .size(Dimensions.Component.legendDot)
                    .clip(CircleShape)
                    .background(slice.color.donutBaseOn(rowFill))
            )
        },
        modifier = modifier,
        active = active
    )
}

private fun TagData.sliceKey(): String = if (isUntagged) UNTAGGED_KEY else name
