package com.pennywiseai.tracker.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.ui.icons.categoryLabel
import com.pennywiseai.tracker.ui.text.rememberSyncedTextFieldState
import com.pennywiseai.tracker.ui.text.withCommittedText
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoryEditDialog(
    category: CategoryEntity? = null,
    defaultIsIncome: Boolean = false,
    lockType: Boolean = false,
    // Pre-filled name for a new category, e.g. the picker's search (#1058).
    initialName: String = "",
    // Candidate parents for the "Parent category" picker (#374); empty hides it.
    parentOptions: List<CategoryEntity> = emptyList(),
    onDismiss: () -> Unit,
    onSave: (name: String, color: String, isIncome: Boolean, icon: String?, parentId: Long?) -> Unit,
    onDelete: (() -> Unit)? = null
) {
    // Saveable, so a rotation keeps the draft (the picker over a notification restores the dialog).
    var name by rememberSaveable { mutableStateOf(category?.name ?: initialName) }
    var isIncome by rememberSaveable { mutableStateOf(category?.isIncome ?: defaultIsIncome) }
    var parentId by rememberSaveable { mutableStateOf(category?.parentId) }
    // Only top-level categories of the same type can be parents (one level deep).
    val parentCandidates = parentOptions.filter { it.parentId == null && it.isIncome == isIncome && it.id != category?.id }
    // A category with children can't itself become a child.
    val hasChildren = category != null && parentOptions.any { it.parentId == category.id }
    var nameError by remember { mutableStateOf(false) }
    var selectedColor by rememberSaveable { mutableStateOf(category?.color ?: "#4CAF50") }
    val emojiState = rememberTextFieldState(category?.icon ?: "")
    val emoji = emojiState.text.toString()
    var showDeleteConfirm by remember { mutableStateOf(false) }

    val swatch = selectedColor.toColorOr(MaterialTheme.colorScheme.primary)
    PennyWiseFormSheet(
        onDismissRequest = onDismiss,
        title = stringResource(if (category == null) R.string.category_edit_title_add else R.string.category_edit_title_edit),
        actions = {
            FormSheetButtons(
                dismissText = stringResource(R.string.categories_action_cancel),
                confirmText = stringResource(if (category == null) R.string.category_edit_add else R.string.category_edit_save),
                // Built here, in the sheet's window, so it flushes this sheet's fields.
                onConfirm = withCommittedText {
                    if (name.isNotBlank()) {
                        onSave(name.trim(), selectedColor, isIncome, emoji.ifBlank { null }, parentId)
                    } else {
                        nameError = true
                    }
                },
                confirmEnabled = name.isNotBlank()
            )
            // Discoverable delete for custom categories (the swipe-to-delete
            // gesture stays as a shortcut). System categories never show this.
            if (category != null && !category.isSystem && onDelete != null) {
                TextButton(
                    onClick = { showDeleteConfirm = true },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    ),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = null,
                        modifier = Modifier.size(Dimensions.Icon.small)
                    )
                    Spacer(Modifier.width(Spacing.xs))
                    Text(stringResource(R.string.category_edit_delete))
                }
            }
        }
    ) {
        // Live preview: the category as it will look in lists.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.extraLarge)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .padding(Spacing.md)
                .semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            Box(
                modifier = Modifier
                    .size(Dimensions.Icon.hero)
                    .clip(CircleShape)
                    .background(swatch),
                contentAlignment = Alignment.Center
            ) {
                if (emoji.isNotEmpty()) EmojiGlyph(emoji, Dimensions.Icon.large)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.category_edit_preview),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = name.ifBlank { stringResource(R.string.category_edit_name_label) },
                    style = MaterialTheme.typography.titleLarge,
                    color = if (name.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // Category Name Input
        OutlinedTextField(
            state = rememberSyncedTextFieldState(name) {
                name = it
                nameError = it.isBlank()
            },
            label = { Text(stringResource(R.string.category_edit_name_label)) },
            isError = nameError,
            supportingText = if (nameError) {
                { Text(stringResource(R.string.category_edit_name_required)) }
            } else null,
            lineLimits = TextFieldLineLimits.SingleLine,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedField.shape
        )

        // Category Type Selection — hidden when the type is dictated by
        // context (e.g. adding a category from a transaction edit, where a
        // mismatched type would be filtered out of the picker anyway).
        // A parent's type is fixed while it has children (#374): they'd
        // otherwise end up in the other section without it.
        if (!lockType) {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                FormSheetLabel(stringResource(R.string.category_edit_type))
                ConnectedChoiceRow(
                    options = listOf(false, true),
                    selected = isIncome,
                    onSelect = { income ->
                        if (income != isIncome) {
                            isIncome = income
                            parentId = null
                        }
                    },
                    label = { stringResource(if (it) R.string.category_edit_type_income else R.string.category_edit_type_expense) },
                    enabled = !hasChildren
                )
            }
        }

        // Parent category (#374) — optional, one level deep.
        if (parentCandidates.isNotEmpty() && !hasChildren) {
            var parentMenu by remember { mutableStateOf(false) }
            ExposedDropdownMenuBox(expanded = parentMenu, onExpandedChange = { parentMenu = it }) {
                OutlinedTextField(
                    state = rememberSyncedTextFieldState(
                        parentCandidates.firstOrNull { it.id == parentId }?.name?.let { categoryLabel(it) } ?: stringResource(R.string.category_edit_parent_none)
                    ) {},
                    readOnly = true,
                    label = { Text(stringResource(R.string.category_edit_parent_label)) },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = parentMenu) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                    shape = RoundedField.shape
                )
                ExposedDropdownMenu(expanded = parentMenu, onDismissRequest = { parentMenu = false }, shape = MaterialTheme.shapes.large) {
                    val choices = listOf(null) + parentCandidates
                    choices.forEachIndexed { index, parent ->
                        SelectableDropdownMenuItem(
                            selected = parentId == parent?.id,
                            text = {
                                if (parent == null) Text(stringResource(R.string.category_edit_parent_none))
                                else CategoryChip(category = parent)
                            },
                            onClick = {
                                parentId = parent?.id
                                parentMenu = false
                            },
                            shapes = MenuDefaults.itemShape(index, choices.size),
                            colors = MenuDefaults.selectableItemColors(containerColor = Color.Transparent),
                            selectedLeadingIcon = { Icon(Icons.Filled.Check, contentDescription = null) }
                        )
                    }
                }
            }
        }

        // Icon: one emoji, from the quick picks or the keyboard's own picker (#760).
        // Empty = default icon.
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            OutlinedTextField(
                state = emojiState,
                inputTransformation = singleEmojiInput,
                label = { Text(stringResource(R.string.category_edit_icon_label)) },
                placeholder = { Text(stringResource(R.string.category_edit_icon_placeholder)) },
                lineLimits = TextFieldLineLimits.SingleLine,
                trailingIcon = if (emoji.isNotEmpty()) {
                    {
                        IconButton(onClick = { emojiState.clearText() }, shapes = IconButtonDefaults.shapes()) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.category_edit_clear_icon))
                        }
                    }
                } else null,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedField.shape
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                items(QUICK_EMOJIS) { option ->
                    val picked = option == emoji
                    Box(
                        modifier = Modifier
                            .size(Dimensions.Component.minTouchTarget)
                            .clip(CircleShape)
                            .background(
                                if (picked) MaterialTheme.colorScheme.secondaryContainer
                                else MaterialTheme.colorScheme.surfaceContainerHigh
                            )
                            .selectable(
                                selected = picked,
                                role = Role.RadioButton,
                                onClick = { emojiState.setTextAndPlaceCursorAtEnd(option) }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        EmojiGlyph(option, Dimensions.Icon.medium)
                    }
                }
            }
        }

        // Color Selection
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            FormSheetLabel(stringResource(R.string.category_edit_color))
            ColorSwatchRow(
                selected = selectedColor,
                onSelect = { selectedColor = it },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }

    if (showDeleteConfirm && category != null) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text(stringResource(R.string.category_edit_delete_title)) },
            text = {
                Text(stringResource(R.string.category_edit_delete_message, categoryLabel(category.name)))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        onDelete?.invoke()
                    },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    ),
                    shapes = ButtonDefaults.shapes()
                ) { Text(stringResource(R.string.categories_action_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.categories_action_cancel)) }
            }
        )
    }
}

/** Keeps the icon field to one emoji: see [lastEmoji]. An edit that leaves none is undone. */
private val singleEmojiInput = InputTransformation {
    val typed = toString()
    val kept = lastEmoji(typed)
    if (kept == null) {
        revertAllChanges()
    } else if (kept != typed) {
        replace(0, length, kept)
    }
}

/**
 * The last user-perceived character of [text], or null if it isn't an emoji.
 * A multi-codepoint emoji survives; a second one replaces it; plain letters
 * and punctuation are rejected so the field can't save "c" as an icon.
 */
private fun lastEmoji(text: String): String? {
    if (text.isEmpty()) return ""
    val it = java.text.BreakIterator.getCharacterInstance()
    it.setText(text)
    val end = it.last()
    val start = it.previous()
    val grapheme = if (start < 0) text else text.substring(start, end)
    // ponytail: "anything in the symbol/emoji planes" — no full emoji table.
    return grapheme.takeIf { g -> g.codePoints().anyMatch { cp -> cp >= 0x2600 } }
}

/** One-tap icons for common spending and income categories. */
private val QUICK_EMOJIS = listOf(
    "🍔", "🛒", "☕", "🚗", "⛽", "🏠", "💡", "📱", "🛍️", "🎬", "✈️", "💊",
    "🎓", "🎁", "🐾", "💪", "💰", "💼", "📈", "🏦"
)
