package com.pennywiseai.tracker.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.ui.components.cards.PennyWiseCardV2
import com.pennywiseai.tracker.ui.icons.CategoryIconLibrary
import com.pennywiseai.tracker.ui.icons.CategoryMapping
import com.pennywiseai.tracker.ui.icons.categoryLabel
import com.pennywiseai.tracker.ui.text.rememberSyncedTextFieldState
import com.pennywiseai.tracker.ui.text.withCommittedText
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.GRAPHIC_CONTRAST
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.bestInk
import com.pennywiseai.tracker.ui.theme.inkOnWash

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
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
    onDelete: (() -> Unit)? = null,
    // Why the last Save didn't land, shown on the name until it's edited.
    saveError: String? = null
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
    var shownSaveError by remember(saveError) { mutableStateOf(saveError) }
    var selectedColor by rememberSaveable { mutableStateOf(category?.color ?: "#4CAF50") }
    // The stored icon: a keyboard emoji (#760), a picked icon (`icon:<key>`), or null for the default.
    var icon by rememberSaveable { mutableStateOf(category?.icon?.takeIf { it.isNotBlank() }) }
    var showIconPicker by rememberSaveable { mutableStateOf(false) }
    val iconChoice = CategoryIconLibrary.parse(icon)
    var showDeleteConfirm by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss) {
        PennyWiseCardV2(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Dimensions.Padding.content),
            shape = MaterialTheme.shapes.extraLarge,
            contentPadding = 0.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(Dimensions.Padding.card),
                verticalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                // Title
                Text(
                    text = stringResource(if (category == null) R.string.category_edit_title_add else R.string.category_edit_title_edit),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )

                // Category Name Input
                TextField(
                    state = rememberSyncedTextFieldState(name) {
                        if (it != name) shownSaveError = null
                        name = it
                        nameError = it.isBlank()
                    },
                    label = { Text(stringResource(R.string.category_edit_name_label), fontWeight = FontWeight.SemiBold) },
                    isError = nameError || shownSaveError != null,
                    supportingText = when {
                        nameError -> {
                            { Text(stringResource(R.string.category_edit_name_required)) }
                        }
                        shownSaveError != null -> {
                            { Text(shownSaveError.orEmpty()) }
                        }
                        else -> null
                    },
                    lineLimits = TextFieldLineLimits.SingleLine,
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        focusedLabelColor = MaterialTheme.colorScheme.primary,
                        unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                )

                // Category Type Selection — hidden when the type is dictated by
                // context (e.g. adding a category from a transaction edit, where a
                // mismatched type would be filtered out of the picker anyway).
                if (!lockType) {
                    Column {
                        Text(
                            text = stringResource(R.string.category_edit_type),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(modifier = Modifier.height(Spacing.xs))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                        ) {
                            // A parent's type is fixed while it has children (#374): they'd
                            // otherwise end up in the other section without it.
                            FilterChip(
                                enabled = !hasChildren,
                                selected = !isIncome,
                                shapes = FilterChipDefaults.shapes(),
                                colors = FilterChipDefaults.filterChipColors(),
                                onClick = { isIncome = false; parentId = null },
                                label = { Text(stringResource(R.string.category_edit_type_expense)) },
                                modifier = Modifier.weight(1f)
                            )
                            FilterChip(
                                enabled = !hasChildren,
                                selected = isIncome,
                                shapes = FilterChipDefaults.shapes(),
                                colors = FilterChipDefaults.filterChipColors(),
                                onClick = { isIncome = true; parentId = null },
                                label = { Text(stringResource(R.string.category_edit_type_income)) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                // Parent category (#374) — optional, one level deep.
                if (parentCandidates.isNotEmpty() && !hasChildren) {
                    var parentMenu by remember { mutableStateOf(false) }
                    ExposedDropdownMenuBox(expanded = parentMenu, onExpandedChange = { parentMenu = it }) {
                        TextField(
                            state = rememberSyncedTextFieldState(
                                parentCandidates.firstOrNull { it.id == parentId }?.name?.let { categoryLabel(it) } ?: stringResource(R.string.category_edit_parent_none)
                            ) {},
                            readOnly = true,
                            label = { Text(stringResource(R.string.category_edit_parent_label), fontWeight = FontWeight.SemiBold) },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = parentMenu) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                            shape = MaterialTheme.shapes.large,
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent
                            )
                        )
                        ExposedDropdownMenu(expanded = parentMenu, onDismissRequest = { parentMenu = false }, shape = MaterialTheme.shapes.large) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.category_edit_parent_none)) }, onClick = { parentId = null; parentMenu = false })
                            parentCandidates.forEach { p ->
                                DropdownMenuItem(
                                    text = { CategoryChip(category = p) },
                                    onClick = { parentId = p.id; parentMenu = false }
                                )
                            }
                        }
                    }
                }

                // Icon: picked from the icon grid, or any emoji from the keyboard (#760). Null = default.
                IconField(
                    choice = iconChoice,
                    categoryName = category?.name ?: name,
                    colorHex = selectedColor,
                    onClick = { showIconPicker = true },
                    onClear = { icon = null }
                )

                // Color Selection
                Column {
                    Text(
                        text = stringResource(R.string.category_edit_color),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(modifier = Modifier.height(Spacing.sm))

                    ColorSwatchRow(selected = selectedColor, onSelect = { selectedColor = it })
                }

                // Preview
                PennyWiseCardV2(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    ),
                    contentPadding = Dimensions.Padding.content
                ) {
                    Text(
                        text = stringResource(R.string.category_edit_preview),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(Spacing.xs))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.md)
                    ) {
                        // Show selected color (+ emoji or picked icon if set)
                        Box(
                            modifier = Modifier
                                .size(Dimensions.Icon.medium)
                                .clip(CircleShape)
                                .background(
                                    try { Color(android.graphics.Color.parseColor(selectedColor)) } catch (e: Exception) { MaterialTheme.colorScheme.primary }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            when (iconChoice) {
                                is CategoryIconLibrary.Choice.Emoji -> EmojiGlyph(iconChoice.emoji, Dimensions.Icon.small)
                                is CategoryIconLibrary.Choice.Vector -> Icon(
                                    imageVector = iconChoice.icon.vector,
                                    contentDescription = null,
                                    tint = selectedColor.toColorOr(MaterialTheme.colorScheme.primary).bestInk(),
                                    modifier = Modifier.size(Dimensions.Icon.small)
                                )
                                null -> Unit
                            }
                        }
                        Text(
                            text = name.ifBlank { stringResource(R.string.category_edit_name_label) },
                            style = MaterialTheme.typography.bodyLarge
                        )
                    }
                }

                // Action Buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(stringResource(R.string.categories_action_cancel))
                    }
                    Button(
                        onClick = withCommittedText {
                            if (name.isNotBlank()) {
                                onSave(name.trim(), selectedColor, isIncome, icon, parentId)
                            } else {
                                nameError = true
                            }
                        },
                        modifier = Modifier.weight(1f),
                        enabled = name.isNotBlank(),
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(stringResource(if (category == null) R.string.category_edit_add else R.string.category_edit_save))
                    }
                }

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
        }
    }

    if (showIconPicker) {
        CategoryIconPickerDialog(
            selected = icon,
            onPick = {
                icon = it
                showIconPicker = false
            },
            onDismiss = { showIconPicker = false }
        )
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

/**
 * The dialog's icon row: the current icon on a wash of the category colour, what
 * it is, and a clear button once one is set. Tapping it opens the icon picker.
 */
@Composable
private fun IconField(
    choice: CategoryIconLibrary.Choice?,
    categoryName: String,
    colorHex: String,
    onClick: () -> Unit,
    onClear: () -> Unit
) {
    val alpha = Dimensions.Alpha.categoryTint
    val hue = colorHex.toColorOr(MaterialTheme.colorScheme.primary)
    val avatar = Dimensions.Icon.avatar
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.smd),
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Spacing.md, vertical = Spacing.smd)
    ) {
        Box(
            modifier = Modifier
                .size(avatar)
                .clip(CircleShape)
                .background(hue.copy(alpha = alpha)),
            contentAlignment = Alignment.Center
        ) {
            when (choice) {
                is CategoryIconLibrary.Choice.Emoji -> EmojiGlyph(choice.emoji, avatar * 0.5f, decorative = true)
                is CategoryIconLibrary.Choice.Vector -> Icon(
                    imageVector = choice.icon.vector,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.inkOnWash(hue, alpha, GRAPHIC_CONTRAST),
                    modifier = Modifier.size(avatar * 0.5f)
                )
                // The default: the built-in glyph, passed explicitly so the saved icon
                // still mirrored for this name doesn't show after a clear.
                null -> CategoryIcon(
                    category = categoryName,
                    size = avatar * 0.5f,
                    tint = MaterialTheme.colorScheme.inkOnWash(hue, alpha, GRAPHIC_CONTRAST),
                    decorative = true,
                    icon = (CategoryMapping.categories[categoryName] ?: CategoryMapping.categories.getValue("Others")).icon
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.category_edit_icon),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = when (choice) {
                    is CategoryIconLibrary.Choice.Emoji -> stringResource(R.string.category_edit_icon_emoji)
                    is CategoryIconLibrary.Choice.Vector -> stringResource(choice.icon.label)
                    null -> stringResource(R.string.category_edit_icon_default)
                },
                style = MaterialTheme.typography.bodyLarge
            )
        }
        if (choice != null) {
            IconButton(onClick = onClear, shapes = IconButtonDefaults.shapes()) {
                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.category_edit_clear_icon))
            }
        } else {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
