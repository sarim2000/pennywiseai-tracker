package com.pennywiseai.tracker.presentation.home

import androidx.annotation.StringRes
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.zIndex
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.preferences.HomeSection
import com.pennywiseai.tracker.data.preferences.HomeSectionLayout
import com.pennywiseai.tracker.data.preferences.HomeShortcut
import com.pennywiseai.tracker.data.preferences.HomeShortcutLayout
import com.pennywiseai.tracker.ui.components.cards.GroupedRow
import com.pennywiseai.tracker.ui.components.cards.IconTile
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.RowLabels
import com.pennywiseai.tracker.ui.components.cards.toShape
import com.pennywiseai.tracker.ui.theme.*

/**
 * The "More options" sheet behind Home's menu button: Home's own extras. Settings is the
 * avatar; reading messages again lives in SMS check-up (and a long-press on the sync line).
 * Every row closes the sheet, then runs its action.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeMenuSheet(
    sheetState: SheetState,
    onDismiss: () -> Unit,
    onOpenInsights: () -> Unit,
    onOpenReview: () -> Unit,
    onOpenShareCard: () -> Unit,
    onOpenAchievements: () -> Unit,
    onEditHome: () -> Unit,
    onReadAgain: () -> Unit,
) {
    val rows = listOf(
        // The status pill only shows news, and the floating bar's dock holds Add: a manual re-read lives here.
        Triple(R.string.home_resync_title, Icons.Default.Sync, onReadAgain),
        // Reorder / hide Home sections (#770).
        Triple(R.string.home_menu_edit_home, Icons.Default.Tune, onEditHome),
        Triple(R.string.insights_title, Icons.Default.Insights, onOpenInsights),
        // Week, cycle and year reviews, whatever the Home banner is offering.
        Triple(R.string.review_title, Icons.Default.DateRange, onOpenReview),
        // The share card, and the achievements that feed it.
        Triple(R.string.home_menu_share_card, Icons.Default.Share, onOpenShareCard),
        Triple(R.string.achievements_title, Icons.Default.EmojiEvents, onOpenAchievements),
    )
    ModalBottomSheet(
        onDismissRequest = { onDismiss() },
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        dragHandle = { BottomSheetDefaults.DragHandle() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.Layout.groupedListGap)
        ) {
            Text(
                text = stringResource(R.string.home_menu_title),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(bottom = Spacing.sm)
                    .fillMaxWidth()
            )
            rows.forEachIndexed { i, (label, icon, action) ->
                MenuListItem(
                    headline = stringResource(label),
                    icon = icon,
                    position = ListItemPosition.from(i, rows.size),
                    onClick = {
                        onDismiss()
                        action()
                    }
                )
            }
        }
    }
}

/**
 * A row in the "More options" bottom sheet. Uses the shared grouped-list
 * primitives so it matches the rows in Settings exactly — this sheet is the
 * shortcut *into* Settings, so the two looking different was jarring.
 */
@Composable
private fun MenuListItem(
    headline: String,
    icon: ImageVector,
    position: ListItemPosition,
    onClick: () -> Unit,
) {
    GroupedRow(
        position = position,
        onClick = onClick,
        modifier = Modifier.padding(horizontal = Dimensions.Padding.content),
        horizontalArrangement = Arrangement.spacedBy(Spacing.smd)
    ) {
        // Chrome, not data: the neutral circle Settings rows use.
        IconTile(
            icon = icon,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            size = Dimensions.Icon.list,
            glyphSize = Dimensions.Icon.inline
        )
        RowLabels(title = headline)
    }
}

/**
 * Edit home screen: reorder and hide Home sections (#770), then pick what the
 * shortcut row holds. Rows reorder by dragging
 * their handle; the order lives locally while the finger is down and is saved once
 * on release, so DataStore emissions can't yank the row mid-drag. TalkBack users get
 * "Move up / down" custom actions instead.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun EditHomeSectionsSheet(
    homeSectionLayout: List<Pair<HomeSection, Boolean>>,
    onDismiss: () -> Unit,
    onMoveSection: (HomeSection, Int) -> Unit,
    onReorderSections: (List<HomeSection>) -> Unit,
    onSetSectionVisible: (HomeSection, Boolean) -> Unit,
    shortcuts: List<HomeShortcut>,
    onToggleShortcut: (HomeShortcut) -> Unit
) {
    // One state object for the sheet's lifetime: the handles' pointerInput lambdas
    // capture it once, so it's synced from the saved layout rather than re-keyed.
    var items by remember { mutableStateOf(homeSectionLayout) }
    var dragged by remember { mutableStateOf<HomeSection?>(null) }
    // Skipped mid-drag so a save landing late (or a Switch toggled by a second finger)
    // can't move rows out from under the finger; the next emission catches up.
    LaunchedEffect(homeSectionLayout) { if (dragged == null) items = homeSectionLayout }
    val savedLayout by rememberUpdatedState(homeSectionLayout)
    val reorderSections by rememberUpdatedState(onReorderSections)
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val rowHeights = remember { mutableStateMapOf<HomeSection, Int>() }
    val gapPx = with(LocalDensity.current) { Spacing.Layout.groupedListGap.toPx() }
    val haptics = LocalHapticFeedback.current
    val liftedShape = ListItemPosition.Single.toShape()

    ModalBottomSheet(
        onDismissRequest = { onDismiss() },
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = MaterialTheme.colorScheme.surface,
        dragHandle = { BottomSheetDefaults.DragHandle() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.Layout.groupedListGap)
        ) {
            Text(
                text = stringResource(R.string.home_edit_title),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = stringResource(R.string.home_edit_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(bottom = Spacing.sm)
                    .fillMaxWidth()
            )
            EditHomeShortcuts(
                shortcuts = shortcuts,
                onToggle = onToggleShortcut,
                modifier = Modifier
                    .padding(horizontal = Dimensions.Padding.content)
                    .padding(bottom = Spacing.md)
            )
            items.forEachIndexed { i, (section, isVisible) ->
                // Keyed so a row keeps its composition (and its in-flight drag) as it moves.
                key(section) {
                    val isDragged = dragged == section
                    val sectionLabel = stringResource(section.titleRes())
                    val moveUp = stringResource(R.string.home_edit_move_up, sectionLabel)
                    val moveDown = stringResource(R.string.home_edit_move_down, sectionLabel)
                    GroupedRow(
                        position = if (isDragged) ListItemPosition.Single else ListItemPosition.from(i, items.size),
                        containerColor = if (isDragged) MaterialTheme.colorScheme.surfaceContainerHighest
                        else MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier
                            .padding(horizontal = Dimensions.Padding.content)
                            .onSizeChanged { rowHeights[section] = it.height }
                            .zIndex(if (isDragged) 1f else 0f)
                            .graphicsLayer {
                                translationY = if (isDragged) dragOffset else 0f
                                shadowElevation = if (isDragged) Dimensions.Elevation.dialog.toPx() else 0f
                                shape = liftedShape
                                clip = false
                            },
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                    ) {
                        // Safe to spend is a line in the hero: it shows or hides, it doesn't move.
                        val movable = section != HomeSection.SAFE_TO_SPEND
                        if (!movable) Spacer(Modifier.size(Dimensions.Component.minTouchTarget))
                        if (movable) Icon(
                            Icons.Default.DragIndicator,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .size(Dimensions.Component.minTouchTarget)
                                .padding(Spacing.smd)
                                .pointerInput(Unit) {
                                    detectDragGestures(
                                        // One row at a time: a second finger on another handle is ignored.
                                        onDragStart = start@{
                                            if (dragged != null) return@start
                                            dragged = section
                                            dragOffset = 0f
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        },
                                        onDragEnd = end@{
                                            if (dragged != section) return@end
                                            // Saves the order on screen, not a delta, so it can't drift
                                            // from what the user sees. Always saved: the last emission
                                            // can be older than a write still in flight, so comparing
                                            // against it could drop this drop. DataStore skips a no-op
                                            // write. The on/off state skipped mid-drag is picked up here.
                                            val order = items.map { it.first }
                                            items = HomeSectionLayout.reorder(savedLayout, order)
                                            reorderSections(order)
                                            dragged = null
                                            dragOffset = 0f
                                        },
                                        onDragCancel = cancel@{
                                            if (dragged != section) return@cancel
                                            items = savedLayout
                                            dragged = null
                                            dragOffset = 0f
                                        }
                                    ) { change, amount ->
                                        if (dragged != section) return@detectDragGestures
                                        change.consume()
                                        dragOffset += amount.y
                                        // Swap with a neighbour once the row is past its midpoint; a
                                        // fast flick can cross several rows in one event, so loop.
                                        while (true) {
                                            val at = items.indexOfFirst { it.first == section }
                                            val neighbour = if (dragOffset > 0) at + 1 else at - 1
                                            val step = items.getOrNull(neighbour)
                                                ?.let { (rowHeights[it.first] ?: 0) + gapPx } ?: break
                                            if (step <= 0f || kotlin.math.abs(dragOffset) <= step / 2) break
                                            items = HomeSectionLayout.move(items, section, neighbour - at)
                                            dragOffset -= if (neighbour > at) step else -step
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                    }
                                }
                        )
                        Text(
                            text = sectionLabel,
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (isVisible) MaterialTheme.colorScheme.onSurface
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            // On the label, the row's focusable node, since the Surface
                            // doesn't merge its children and the handle has no semantics.
                            // It also carries the switch, so the row is one TalkBack stop.
                            modifier = Modifier
                                .weight(1f)
                                .semantics {
                                    role = Role.Switch
                                    toggleableState = ToggleableState(isVisible)
                                    onClick { onSetSectionVisible(section, !isVisible); true }
                                    customActions = listOfNotNull(
                                        CustomAccessibilityAction(moveUp) { onMoveSection(section, -1); true }.takeIf { movable && i > 0 },
                                        CustomAccessibilityAction(moveDown) { onMoveSection(section, +1); true }.takeIf { movable && i < items.lastIndex }
                                    )
                                }
                        )
                        Switch(
                            checked = isVisible,
                            onCheckedChange = { on -> onSetSectionVisible(section, on) },
                            modifier = Modifier.clearAndSetSemantics { }
                        )
                    }
                }
            }
        }
    }
}

/** The shortcut row's picks, in catalogue order; the row shows them in the order picked. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditHomeShortcuts(
    shortcuts: List<HomeShortcut>,
    onToggle: (HomeShortcut) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Text(
            text = stringResource(R.string.home_edit_shortcuts_title),
            style = MaterialTheme.typography.titleSmall
        )
        Text(
            text = stringResource(R.string.home_edit_shortcuts_description, HomeShortcutLayout.MAX),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            val full = shortcuts.size >= HomeShortcutLayout.MAX
            HomeShortcut.entries.forEach { shortcut ->
                val picked = shortcut in shortcuts
                FilterChip(
                    selected = picked,
                    onClick = { onToggle(shortcut) },
                    // A full row takes no more until one is taken out.
                    enabled = picked || !full,
                    label = { Text(stringResource(shortcut.labelRes())) },
                    leadingIcon = if (picked) {
                        { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) }
                    } else {
                        null
                    },
                    shapes = FilterChipDefaults.shapes()
                )
            }
        }
    }
}

@StringRes
private fun HomeSection.titleRes(): Int = when (this) {
    HomeSection.SAFE_TO_SPEND -> R.string.home_section_safe_to_spend
    HomeSection.SHORTCUTS -> R.string.home_section_shortcuts
    HomeSection.BUDGETS -> R.string.home_section_budgets
    HomeSection.UNSORTED -> R.string.home_section_unsorted
    HomeSection.INSIGHTS -> R.string.home_section_insights
    HomeSection.GOALS -> R.string.home_section_goals
    HomeSection.LOANS -> R.string.home_section_loans
    HomeSection.REIMBURSEMENTS -> R.string.reimburse_screen_title
    HomeSection.GROUPS -> R.string.home_section_groups
    HomeSection.RECENT_TRANSACTIONS -> R.string.home_section_recent
    HomeSection.ACCOUNTS -> R.string.home_section_accounts
    HomeSection.SUBSCRIPTIONS -> R.string.home_section_coming_up
    HomeSection.MONEY_IN_MOTION -> R.string.home_section_money_in_motion
    HomeSection.ACTIVITY -> R.string.home_section_activity
}
