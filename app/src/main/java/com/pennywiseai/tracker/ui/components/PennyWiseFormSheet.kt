package com.pennywiseai.tracker.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import kotlinx.coroutines.launch

/**
 * A full-width bottom sheet for anything the user fills in: text fields,
 * pickers, choice rows, toggles, long option lists. Short yes/no
 * confirmations stay `AlertDialog` (see docs/design.md, "Dialogs vs sheets").
 *
 * The title stays on top and [actions] stay pinned to the bottom, above the
 * keyboard, while [content] scrolls between them. The sheet opens fully
 * expanded (no half-height stop), so a form never starts cut off. An amount
 * field inside gets its operator row without a host of its own.
 *
 * [onDismissRequest] runs once the sheet has slid away, whether by a swipe, a
 * scrim tap, back, or [FormSheetScope.dismiss] (use that for a Cancel button).
 * While [dismissible] is false (e.g. a delete is running) none of those close it.
 * [swipeToDismiss] false turns off only the drag: a long form with edits in it
 * shouldn't be thrown away by a stray swipe, while Cancel, back and the scrim still close it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PennyWiseFormSheet(
    onDismissRequest: () -> Unit,
    title: String,
    actions: @Composable FormSheetScope.() -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    dismissible: Boolean = true,
    swipeToDismiss: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val canDismiss by rememberUpdatedState(dismissible)
    val sheetState = rememberBottomSheetState(
        SheetValue.Hidden,
        setOf(SheetValue.Hidden, SheetValue.Expanded),
        { it != SheetValue.Hidden || canDismiss },
    )
    val scope = rememberCoroutineScope()
    val sheetScope = FormSheetScope {
        if (!canDismiss) return@FormSheetScope
        scope.launch { sheetState.hide() }.invokeOnCompletion {
            if (!sheetState.isVisible) onDismissRequest()
        }
    }
    // Guarded here too: a dismissal can reach the window without asking the sheet state.
    ModalBottomSheet(
        onDismissRequest = { if (canDismiss) onDismissRequest() },
        sheetState = sheetState,
        modifier = modifier,
        sheetGesturesEnabled = swipeToDismiss,
    ) {
        // A press that began before the sheet started sliding away (Save held while
        // another finger taps Cancel) stays routed to its button. Eating its lift
        // here, before the button sees it, cancels that click.
        Box(
            Modifier.pointerInput(sheetState) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (sheetState.targetValue == SheetValue.Hidden) {
                            event.changes.forEach { if (it.changedToUpIgnoreConsumed()) it.consume() }
                        }
                    }
                }
            },
        ) {
            Column(Modifier.fillMaxWidth().imePadding()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Dimensions.Padding.dialog)
                        .padding(bottom = Spacing.md),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.semantics { heading() },
                    )
                    if (subtitle != null) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                // The host keeps an amount field's operator row pinned under the
                // scrolling form rather than at the end of it.
                AmountBarDialogHost(Modifier.weight(1f, fill = false)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = Dimensions.Padding.dialog)
                            .padding(bottom = Spacing.md),
                        verticalArrangement = Arrangement.spacedBy(Spacing.md),
                        content = content,
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = Dimensions.Padding.dialog, vertical = Spacing.md),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                ) {
                    sheetScope.actions()
                }
            }
            // While the sheet slides away (Cancel, swipe, scrim, back) its buttons
            // would still take new taps, so a Delete or Activate could run after the
            // user backed out. A sibling over the form swallows them without
            // consuming; the sheet's own drag sits on the parent, so a swipe back up
            // still works.
            if (sheetState.targetValue == SheetValue.Hidden) {
                Box(
                    Modifier
                        .matchParentSize()
                        .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
                )
            }
        }
    }
}

/** What [PennyWiseFormSheet]'s action slot can do besides lay out buttons. */
fun interface FormSheetScope {
    /** Slides the sheet away, then calls the sheet's `onDismissRequest`. */
    fun dismiss()
}

/**
 * The usual footer: [dismissText] (slides the sheet away) and a filled
 * [confirmText] button sharing the row. [destructive] tints the confirm button
 * with the error role, for a sheet whose main action deletes something.
 */
@Composable
fun FormSheetScope.FormSheetButtons(
    dismissText: String,
    confirmText: String,
    onConfirm: () -> Unit,
    confirmEnabled: Boolean = true,
    destructive: Boolean = false,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        TextButton(
            onClick = ::dismiss,
            modifier = Modifier.weight(1f),
            shapes = ButtonDefaults.shapes(),
        ) { Text(dismissText) }
        Button(
            onClick = onConfirm,
            enabled = confirmEnabled,
            modifier = Modifier.weight(1f),
            shapes = ButtonDefaults.shapes(),
            colors = if (destructive) {
                ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                )
            } else {
                ButtonDefaults.buttonColors()
            },
        ) { Text(confirmText) }
    }
}

/** A small section caption inside a form sheet ("Color", "Type", …). */
@Composable
fun FormSheetLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.semantics { heading() },
    )
}
