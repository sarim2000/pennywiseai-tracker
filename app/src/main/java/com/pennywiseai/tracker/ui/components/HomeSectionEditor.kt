package com.pennywiseai.tracker.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.preferences.HomeSection
import com.pennywiseai.tracker.ui.components.cards.GroupedRow
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.theme.Spacing

/** Localized display label resource for a [HomeSection]. */
@StringRes
fun HomeSection.titleRes(): Int = when (this) {
    HomeSection.SPENT_THIS_MONTH -> R.string.balance_card_spent_this_month
    HomeSection.SAFE_TO_SPEND -> R.string.home_section_safe_to_spend
    HomeSection.BUDGETS -> R.string.home_section_budgets
    HomeSection.FINANCIAL_BRAIN -> R.string.home_section_financial_brain
    HomeSection.GOALS -> R.string.home_section_goals
    HomeSection.LOANS -> R.string.home_section_loans
    HomeSection.GROUPS -> R.string.home_section_groups
    HomeSection.RECENT_TRANSACTIONS -> R.string.home_section_recent_transactions
    HomeSection.ACCOUNTS -> R.string.home_section_accounts
    HomeSection.SUBSCRIPTIONS -> R.string.home_section_subscriptions
    HomeSection.MONEY_IN_MOTION -> R.string.home_section_money_in_motion
    HomeSection.ACTIVITY -> R.string.home_section_activity
}

/**
 * Shared reorder + visibility list for Home sections, used by both Home's
 * "Edit home screen" sheet and the onboarding Home customization step.
 */
@Composable
fun HomeSectionListEditor(
    layout: List<Pair<HomeSection, Boolean>>,
    onMoveSection: (HomeSection, Int) -> Unit,
    onSetSectionVisible: (HomeSection, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    rowModifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.Layout.groupedListGap)
    ) {
        layout.forEachIndexed { i, (section, isVisible) ->
            GroupedRow(
                position = ListItemPosition.from(i, layout.size),
                modifier = rowModifier,
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                val sectionLabel = stringResource(section.titleRes())
                Text(
                    text = sectionLabel,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (isVisible) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    enabled = i > 0,
                    onClick = { onMoveSection(section, -1) },
                    shapes = IconButtonDefaults.shapes()
                ) {
                    Icon(
                        Icons.Default.KeyboardArrowUp,
                        contentDescription = stringResource(R.string.home_edit_move_up, sectionLabel)
                    )
                }
                IconButton(
                    enabled = i < layout.lastIndex,
                    onClick = { onMoveSection(section, +1) },
                    shapes = IconButtonDefaults.shapes()
                ) {
                    Icon(
                        Icons.Default.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.home_edit_move_down, sectionLabel)
                    )
                }
                Switch(
                    checked = isVisible,
                    onCheckedChange = { on -> onSetSectionVisible(section, on) }
                )
            }
        }
    }
}
