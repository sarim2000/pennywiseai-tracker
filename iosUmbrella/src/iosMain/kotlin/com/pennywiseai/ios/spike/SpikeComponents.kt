// S1 spike code: simplified copies of :app's GroupedList, TransactionItem and
// BalanceCard (ui/components/cards). The shared versions land in core/ui in M6.7.
package com.pennywiseai.ios.spike

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal object SpikeSpacing {
    val xxs = 2.dp
    val xs = 4.dp
    val sm = 8.dp
    val smd = 12.dp
    val md = 16.dp
    val lg = 24.dp
    val screenHorizontal = 16.dp
    val sectionGap = 20.dp
    val minTouchTarget = 48.dp
}

internal enum class ListItemPosition {
    Top,
    Middle,
    Bottom,
    Single,
    ;

    companion object {
        fun from(index: Int, size: Int): ListItemPosition = when {
            size <= 1 -> Single
            index == 0 -> Top
            index == size - 1 -> Bottom
            else -> Middle
        }
    }
}

@Composable
internal fun ListItemPosition.toShape(): CornerBasedShape {
    val outer = MaterialTheme.shapes.large
    val inner = MaterialTheme.shapes.small
    return when (this) {
        ListItemPosition.Top -> outer.copy(bottomStart = inner.bottomStart, bottomEnd = inner.bottomEnd)
        ListItemPosition.Middle -> inner
        ListItemPosition.Bottom -> outer.copy(topStart = inner.topStart, topEnd = inner.topEnd)
        ListItemPosition.Single -> outer
    }
}

@Composable
internal fun GroupedList(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        content = content,
    )
}

@Composable
internal fun GroupedRow(
    position: ListItemPosition,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    contentPadding: PaddingValues = PaddingValues(horizontal = SpikeSpacing.md, vertical = SpikeSpacing.smd),
    content: @Composable RowScope.() -> Unit,
) {
    val ink = MaterialTheme.colorScheme.contentColorFor(containerColor)
        .takeOrElse { MaterialTheme.colorScheme.onSurface }
    val row: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = SpikeSpacing.minTouchTarget)
                .padding(contentPadding),
            horizontalArrangement = Arrangement.spacedBy(SpikeSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
    if (onClick == null) {
        Surface(
            modifier = modifier.fillMaxWidth(),
            color = containerColor,
            contentColor = ink,
            shape = position.toShape(),
            content = row,
        )
    } else {
        SegmentedListItem(
            onClick = onClick,
            shapes = ListItemDefaults.shapes(shape = position.toShape()),
            modifier = modifier.fillMaxWidth().defaultMinSize(minHeight = SpikeSpacing.minTouchTarget),
            colors = ListItemDefaults.segmentedColors(containerColor = containerColor, contentColor = ink),
            contentPadding = PaddingValues(),
            content = row,
        )
    }
}

@Composable
internal fun SectionHeader(title: String, modifier: Modifier = Modifier) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
            .padding(start = SpikeSpacing.xs, top = SpikeSpacing.sectionGap, bottom = SpikeSpacing.sm)
            .semantics { heading() },
    )
}

/** The leading avatar: the merchant's initial in a category-tinted circle. */
@Composable
private fun TransactionAvatar(tx: MockTransaction) {
    val scheme = MaterialTheme.colorScheme
    val fill = when (tx.type) {
        TxType.Income -> scheme.tertiaryContainer
        TxType.Expense -> scheme.secondaryContainer
        TxType.Transfer -> scheme.primaryContainer
    }
    Box(
        modifier = Modifier.size(40.dp).clip(CircleShape).background(fill),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = tx.merchant.take(1),
            style = MaterialTheme.typography.titleMedium,
            color = scheme.contentColorFor(fill),
        )
    }
}

@Composable
internal fun TransactionRow(
    tx: MockTransaction,
    position: ListItemPosition,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val (prefix, color) = when (tx.type) {
        TxType.Income -> "+" to scheme.income
        TxType.Expense -> "-" to scheme.expense
        TxType.Transfer -> "" to scheme.onSurfaceVariant
    }
    val amount = isolateLtr(prefix + formatMoney(tx.amountMinor, tx.currency))
    GroupedRow(position = position, onClick = onClick, modifier = modifier) {
        TransactionAvatar(tx)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SpikeSpacing.xxs)) {
            Text(
                text = tx.merchant,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${tx.category} \u00B7 ${tx.time}",
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = amount,
            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            color = color,
            maxLines = 1,
        )
    }
}

/**
 * Home's hero: this month's spending in [currency] on a tonal primary card,
 * with the other currencies listed separately, never added in.
 */
@Composable
internal fun BalanceCard(
    spending: Map<String, Long>,
    currency: String,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    Surface(
        onClick = { expanded = !expanded },
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = scheme.primaryContainer,
        contentColor = scheme.onPrimaryContainer,
    ) {
        Column(Modifier.padding(SpikeSpacing.md), verticalArrangement = Arrangement.spacedBy(SpikeSpacing.sm)) {
            Text("Spent this month", style = MaterialTheme.typography.titleMedium)
            Text(
                text = isolateLtr(formatMoney(spending[currency] ?: 0, currency)),
                style = heroAmountStyle,
                maxLines = 1,
                // As on Android: a long amount (or a large text size) shrinks to fit.
                autoSize = TextAutoSize.StepBased(minFontSize = 20.sp, maxFontSize = heroAmountStyle.fontSize),
            )
            Text("11 days left", style = MaterialTheme.typography.bodyMedium)
            if (expanded) {
                Spacer(Modifier.height(SpikeSpacing.sm))
                spending.filterKeys { it != currency }.forEach { (code, minor) ->
                    Text(
                        text = "Also spent ${isolateLtr(formatMoney(minor, code))}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}

/** The profile avatar at the end of each tab header: a cookie shape, as on Android. */
@Composable
internal fun ProfileAvatar(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        onClick = onClick,
        shape = MaterialShapes.Cookie9Sided.toShape(),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = modifier.size(SpikeSpacing.minTouchTarget).semantics { contentDescription = "Settings" },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text("P", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
internal fun TabHeader(title: String, onOpenSettings: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = SpikeSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.semantics { heading() },
            )
            // Placeholder content until the real features land (M6–M8).
            Text(
                text = "Preview · sample data",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        ProfileAvatar(onClick = onOpenSettings)
    }
}
