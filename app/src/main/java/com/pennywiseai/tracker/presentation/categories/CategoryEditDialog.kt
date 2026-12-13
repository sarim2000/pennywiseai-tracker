package com.pennywiseai.tracker.presentation.categories

import com.pennywiseai.tracker.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.ui.components.CategoryChip
import com.pennywiseai.tracker.ui.components.ColorSwatchRow
import com.pennywiseai.tracker.ui.components.EmojiGlyph
import com.pennywiseai.tracker.ui.components.cards.PennyWiseCardV2
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.isDarkTheme
import com.pennywiseai.tracker.ui.theme.tag_needs_dark
import com.pennywiseai.tracker.ui.theme.tag_needs_light
import com.pennywiseai.tracker.ui.theme.tag_on_needs_dark
import com.pennywiseai.tracker.ui.theme.tag_on_needs_light
import com.pennywiseai.tracker.ui.theme.tag_wants_dark
import com.pennywiseai.tracker.ui.theme.tag_wants_light
import com.pennywiseai.tracker.ui.theme.tag_on_wants_dark
import com.pennywiseai.tracker.ui.theme.tag_on_wants_light
import com.pennywiseai.tracker.ui.icons.categoryLabel
import com.pennywiseai.tracker.ui.icons.CategoryMapping


import com.pennywiseai.tracker.data.database.entity.CategoryType
import com.pennywiseai.tracker.data.database.entity.categoryType

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CategoryEditDialog(
    category: CategoryEntity? = null,
    defaultIsIncome: Boolean = false,
    defaultIsInvestment: Boolean = false,
    lockType: Boolean = false,
    // Candidate parents for the "Parent category" picker (#374); empty hides it.
    parentOptions: List<CategoryEntity> = emptyList(),
    onDismiss: () -> Unit,
    onSave: (name: String, color: String, isIncome: Boolean, isInvestment: Boolean, icon: String?, parentId: Long?, defaultTag: String?) -> Unit,
    onDelete: (() -> Unit)? = null
) {
    var name by remember { mutableStateOf(category?.name ?: "") }
    var categoryType by remember {
        mutableStateOf(
            when {
                category?.isInvestment == true || defaultIsInvestment -> CategoryType.INVESTMENT
                category?.isIncome == true || defaultIsIncome -> CategoryType.INCOME
                else -> CategoryType.EXPENSE
            }
        )
    }
    var defaultTag by remember { mutableStateOf(category?.defaultTag ?: "WANTS") }
    var parentId by remember { mutableStateOf(category?.parentId) }
    // Only top-level categories of the same type can be parents (one level deep).
    val parentCandidates = parentOptions.filter {
        it.parentId == null && it.categoryType == categoryType && it.id != category?.id
    }
    // A category with children can't itself become a child.
    val hasChildren = category != null && parentOptions.any { it.parentId == category.id }
    var nameError by remember { mutableStateOf(false) }
    var selectedColor by remember { mutableStateOf(category?.color ?: "#4CAF50") }
    var emoji by remember { mutableStateOf(category?.icon ?: "") }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss) {
        PennyWiseCardV2(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Dimensions.Padding.content),
            shape = RoundedCornerShape(28.dp),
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
                    value = name,
                    onValueChange = {
                        name = it
                        nameError = it.isBlank()
                    },
                    label = { Text(stringResource(R.string.category_edit_name_label), fontWeight = FontWeight.SemiBold) },
                    isError = nameError,
                    supportingText = if (nameError) {
                        { Text(stringResource(R.string.category_edit_name_required)) }
                    } else null,
                    singleLine = true,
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
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                        ) {
                            // A parent's type is fixed while it has children (#374): they'd
                            // otherwise end up in the other section without it.
                            FilterChip(
                                enabled = !hasChildren,
                                selected = categoryType == CategoryType.EXPENSE,
                                shapes = FilterChipDefaults.shapes(),
                                colors = FilterChipDefaults.filterChipColors(),
                                onClick = { categoryType = CategoryType.EXPENSE; parentId = null },
                                label = { Text(stringResource(R.string.category_edit_type_expense)) },
                                leadingIcon = if (categoryType == CategoryType.EXPENSE) {
                                    { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(Dimensions.Icon.small)) }
                                } else null,
                                modifier = Modifier.fillMaxWidth()
                            )
                            FilterChip(
                                enabled = !hasChildren,
                                selected = categoryType == CategoryType.INCOME,
                                shapes = FilterChipDefaults.shapes(),
                                colors = FilterChipDefaults.filterChipColors(),
                                onClick = { categoryType = CategoryType.INCOME; parentId = null },
                                label = { Text(stringResource(R.string.category_edit_type_income)) },
                                leadingIcon = if (categoryType == CategoryType.INCOME) {
                                    { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(Dimensions.Icon.small)) }
                                } else null,
                                modifier = Modifier.fillMaxWidth()
                            )
                            FilterChip(
                                enabled = !hasChildren,
                                selected = categoryType == CategoryType.INVESTMENT,
                                shapes = FilterChipDefaults.shapes(),
                                colors = FilterChipDefaults.filterChipColors(),
                                onClick = { categoryType = CategoryType.INVESTMENT; parentId = null },
                                label = { Text(stringResource(R.string.category_edit_type_investment)) },
                                leadingIcon = if (categoryType == CategoryType.INVESTMENT) {
                                    { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(Dimensions.Icon.small)) }
                                } else null,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                // Default Tag Selection (NEEDS vs WANTS) for Expense categories
                if (categoryType == CategoryType.EXPENSE) {
                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Default Tag",
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "Required (choose one)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Spacer(modifier = Modifier.height(Spacing.xs))
                        val isDark = isDarkTheme()
                        val needsBg = if (isDark) tag_needs_dark else tag_needs_light
                        val needsFg = if (isDark) tag_on_needs_dark else tag_on_needs_light
                        val wantsBg = if (isDark) tag_wants_dark else tag_wants_light
                        val wantsFg = if (isDark) tag_on_wants_dark else tag_on_wants_light

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                        ) {
                            val isNeeds = defaultTag.equals("NEEDS", ignoreCase = true)
                            FilterChip(
                                selected = isNeeds,
                                onClick = { defaultTag = "NEEDS" },
                                label = {
                                    Text(
                                        "NEEDS",
                                        fontWeight = if (isNeeds) FontWeight.Bold else FontWeight.Normal,
                                        modifier = Modifier.fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally)
                                    )
                                },
                                leadingIcon = if (isNeeds) {
                                    { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(Dimensions.Icon.small)) }
                                } else null,
                                modifier = Modifier.weight(1f),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = isNeeds,
                                    borderColor = MaterialTheme.colorScheme.outlineVariant,
                                    selectedBorderColor = Color.Transparent
                                ),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = needsBg,
                                    selectedLabelColor = needsFg,
                                    selectedLeadingIconColor = needsFg
                                )
                            )

                            val isWants = defaultTag.equals("WANTS", ignoreCase = true)
                            FilterChip(
                                selected = isWants,
                                onClick = { defaultTag = "WANTS" },
                                label = {
                                    Text(
                                        "WANTS",
                                        fontWeight = if (isWants) FontWeight.Bold else FontWeight.Normal,
                                        modifier = Modifier.fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally)
                                    )
                                },
                                leadingIcon = if (isWants) {
                                    { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(Dimensions.Icon.small)) }
                                } else null,
                                modifier = Modifier.weight(1f),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = isWants,
                                    borderColor = MaterialTheme.colorScheme.outlineVariant,
                                    selectedBorderColor = Color.Transparent
                                ),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = wantsBg,
                                    selectedLabelColor = wantsFg,
                                    selectedLeadingIconColor = wantsFg
                                )
                            )
                        }
                    }
                }

                // Parent category (#374) — optional, one level deep.
                if (parentCandidates.isNotEmpty() && !hasChildren) {
                    var parentMenu by remember { mutableStateOf(false) }
                    ExposedDropdownMenuBox(expanded = parentMenu, onExpandedChange = { parentMenu = it }) {
                        TextField(
                            value = parentCandidates.firstOrNull { it.id == parentId }?.name?.let { categoryLabel(it) } ?: stringResource(R.string.category_edit_parent_none),
                            onValueChange = {},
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
                        ExposedDropdownMenu(expanded = parentMenu, onDismissRequest = { parentMenu = false }) {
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

                // Emoji Icon Input
                TextField(
                    value = emoji,
                    onValueChange = { emoji = it },
                    label = { Text(stringResource(R.string.category_edit_icon_label), fontWeight = FontWeight.SemiBold) },
                    placeholder = { Text(stringResource(R.string.category_edit_icon_placeholder)) },
                    trailingIcon = {
                        if (emoji.isNotEmpty()) {
                            IconButton(onClick = { emoji = "" }) {
                                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.category_edit_clear_icon))
                            }
                        }
                    },
                    singleLine = true,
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
                        val parsedColor = try {
                            Color(android.graphics.Color.parseColor(selectedColor))
                        } catch (e: Exception) {
                            MaterialTheme.colorScheme.primary
                        }
                        val builtinInfo = category?.name?.let { CategoryMapping.categories[it] }
                        val isLightBackground = runCatching {
                            androidx.core.graphics.ColorUtils.calculateLuminance(android.graphics.Color.parseColor(selectedColor)) > 0.5
                        }.getOrDefault(false)
                        val previewContentColor = if (isLightBackground) Color.Black else Color.White
                        Box(
                            modifier = Modifier
                                .size(Dimensions.Icon.medium)
                                .clip(CircleShape)
                                .background(parsedColor),
                            contentAlignment = Alignment.Center
                        ) {
                            if (emoji.isNotBlank()) {
                                EmojiGlyph(emoji.trim(), Dimensions.Icon.small, color = previewContentColor)
                            } else if (builtinInfo != null) {
                                Icon(
                                    imageVector = builtinInfo.icon,
                                    contentDescription = null,
                                    tint = previewContentColor,
                                    modifier = Modifier.size(Dimensions.Icon.small)
                                )
                            } else {
                                val letter = name.trim().firstOrNull()?.uppercase()
                                if (letter != null) {
                                    Text(
                                        text = letter,
                                        color = previewContentColor,
                                        fontWeight = FontWeight.Bold,
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                }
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
                        onClick = {
                            if (name.isNotBlank()) {
                                val resolvedIcon = emoji.trim().ifBlank { null }
                                val isIncome = categoryType == CategoryType.INCOME
                                val isInvestment = categoryType == CategoryType.INVESTMENT
                                val resolvedDefaultTag = if (categoryType == CategoryType.EXPENSE) defaultTag else null
                                onSave(name.trim(), selectedColor, isIncome, isInvestment, resolvedIcon, parentId, resolvedDefaultTag)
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
 * Checks whether a single grapheme cluster contains an emoji codepoint.
 */
private fun isEmoji(grapheme: String): Boolean {
    return grapheme.codePoints().anyMatch { cp ->
        (cp in 0x1F300..0x1FAFF) ||
        (cp in 0x2600..0x27BF) ||
        (cp in 0x2300..0x23FF) ||
        (cp in 0x2B00..0x2BFF) ||
        (cp in 0x1F000..0x1F2FF) ||
        (cp in 0x1F900..0x1F9FF) ||
        (cp in 0x1FA70..0x1FAFF) ||
        (Character.getType(cp) == Character.SURROGATE.toInt()) ||
        (Character.getType(cp) == Character.OTHER_SYMBOL.toInt())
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
    return grapheme.takeIf { isEmoji(it) }
}
