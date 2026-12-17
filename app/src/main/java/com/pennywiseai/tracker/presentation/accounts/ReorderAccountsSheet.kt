package com.pennywiseai.tracker.presentation.accounts

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.zIndex
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.ui.components.cards.GroupedRow
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.SectionHeaderV2
import com.pennywiseai.tracker.ui.components.cards.toShape
import com.pennywiseai.tracker.ui.theme.*

private fun AccountBalanceEntity.orderKey() = IgnoredAccountsStore.keyFor(bankName, accountLast4)

/**
 * Drag the accounts into the order Home and Accounts list them in (#1395). Each
 * group (bank accounts, cards, loans) is reordered on its own, since the screens
 * keep the groups apart. Saved on every drop, like Edit home screen's sections.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReorderAccountsSheet(
    groups: List<Pair<String, List<AccountBalanceEntity>>>,
    onReorder: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    // The sheet's own copy: rows move under the finger before anything is saved.
    // Labels come with it: the live groups can change under an open sheet (an account edit landing).
    var items by remember { mutableStateOf(groups) }
    val save = { onReorder(items.flatMap { it.second }.map { it.orderKey() }) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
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
                text = stringResource(R.string.manage_accounts_reorder_title),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = stringResource(R.string.manage_accounts_reorder_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = Dimensions.Padding.content)
            )
            items.forEachIndexed { g, (label, accounts) ->
                SectionHeaderV2(
                    title = label,
                    topSpacing = Spacing.md,
                    modifier = Modifier.padding(horizontal = Dimensions.Padding.content)
                )
                ReorderableAccounts(
                    accounts = accounts,
                    onMove = { moved -> items = items.toMutableList().also { it[g] = label to moved } },
                    onDrop = save
                )
            }
        }
    }
}

/**
 * One group's rows, each dragged by its handle. The drag mirrors Edit home screen's
 * (HomeSheets): the row follows the finger and swaps with a neighbour once past its
 * midpoint. TalkBack gets "Move up" / "Move down" actions instead.
 */
@Composable
private fun ReorderableAccounts(
    accounts: List<AccountBalanceEntity>,
    onMove: (List<AccountBalanceEntity>) -> Unit,
    onDrop: () -> Unit,
) {
    // Read and written in place by the gesture, so several swaps in one event see each other.
    var current by remember { mutableStateOf(accounts) }
    var dragged by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val rowHeights = remember { mutableStateMapOf<String, Int>() }
    val gapPx = with(LocalDensity.current) { Spacing.Layout.groupedListGap.toPx() }
    val haptics = LocalHapticFeedback.current
    val liftedShape = ListItemPosition.Single.toShape()

    fun swap(from: Int, to: Int) {
        if (from !in current.indices || to !in current.indices) return
        current = current.toMutableList().also { java.util.Collections.swap(it, from, to) }
        onMove(current)
    }

    current.forEachIndexed { i, account ->
        val rowKey = account.orderKey()
        key(rowKey) {
            val isDragged = dragged == rowKey
            val label = account.displayLabel
            val moveUp = stringResource(R.string.home_edit_move_up, label)
            val moveDown = stringResource(R.string.home_edit_move_down, label)
            GroupedRow(
                position = if (isDragged) ListItemPosition.Single else ListItemPosition.from(i, current.size),
                containerColor = if (isDragged) MaterialTheme.colorScheme.surfaceContainerHighest
                else MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier
                    .padding(horizontal = Dimensions.Padding.content)
                    .onSizeChanged { rowHeights[rowKey] = it.height }
                    .zIndex(if (isDragged) 1f else 0f)
                    .graphicsLayer {
                        translationY = if (isDragged) dragOffset else 0f
                        shadowElevation = if (isDragged) Dimensions.Elevation.dialog.toPx() else 0f
                        shape = liftedShape
                        clip = false
                    },
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                Icon(
                    Icons.Default.DragIndicator,
                    contentDescription = stringResource(R.string.manage_accounts_reorder_handle, label),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(Dimensions.Component.minTouchTarget)
                        .padding(Spacing.smd)
                        .pointerInput(Unit) {
                            detectDragGestures(
                                // One row at a time: a second finger on another handle is ignored.
                                onDragStart = start@{
                                    if (dragged != null) return@start
                                    dragged = rowKey
                                    dragOffset = 0f
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                },
                                onDragEnd = end@{
                                    if (dragged != rowKey) return@end
                                    dragged = null
                                    dragOffset = 0f
                                    onDrop()
                                },
                                onDragCancel = cancel@{
                                    if (dragged != rowKey) return@cancel
                                    dragged = null
                                    dragOffset = 0f
                                    onDrop()
                                }
                            ) { change, amount ->
                                if (dragged != rowKey) return@detectDragGestures
                                change.consume()
                                dragOffset += amount.y
                                // A fast flick can cross several rows in one event, so loop.
                                while (true) {
                                    val at = current.indexOfFirst { it.orderKey() == rowKey }
                                    val neighbour = if (dragOffset > 0) at + 1 else at - 1
                                    val step = current.getOrNull(neighbour)
                                        ?.let { (rowHeights[it.orderKey()] ?: 0) + gapPx } ?: break
                                    if (step <= 0f || kotlin.math.abs(dragOffset) <= step / 2) break
                                    swap(at, neighbour)
                                    dragOffset -= if (neighbour > at) step else -step
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            }
                        }
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier
                        .weight(1f)
                        .semantics {
                            customActions = listOfNotNull(
                                CustomAccessibilityAction(moveUp) { swap(i, i - 1); onDrop(); true }.takeIf { i > 0 },
                                CustomAccessibilityAction(moveDown) { swap(i, i + 1); onDrop(); true }.takeIf { i < current.lastIndex }
                            )
                        }
                )
            }
        }
    }
}
