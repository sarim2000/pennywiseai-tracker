package com.pennywiseai.tracker.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.ui.icons.CategoryIconLibrary
import com.pennywiseai.tracker.ui.icons.CategoryMapping
import com.pennywiseai.tracker.ui.icons.categoryLabel
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing

/**
 * A category's icon and name, inline. Used in dropdowns, picker fields, and
 * anywhere categories are listed in a line of text.
 */
@Composable
fun CategoryChip(
    category: CategoryEntity,
    modifier: Modifier = Modifier,
    showText: Boolean = true
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start
    ) {
        // Emoji if the user picked one (#760), else the picked or built-in icon in its colour.
        // Silent like the dot it replaced: every caller shows the name beside it.
        val choice = CategoryIconLibrary.parse(category.icon)
        Box(modifier = Modifier.padding(end = if (showText) Spacing.xs else 0.dp)) {
            if (choice is CategoryIconLibrary.Choice.Emoji) {
                EmojiGlyph(choice.emoji, Dimensions.Icon.small, decorative = true)
            } else {
                CategoryIcon(
                    category = category.name,
                    size = Dimensions.Icon.small,
                    decorative = true,
                    icon = (choice as? CategoryIconLibrary.Choice.Vector)?.icon?.vector
                )
            }
        }

        // Category name
        if (showText) {
            Text(
                text = categoryLabel(category.name),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * A category's icon (its emoji, #760, or picked icon) on a wash of its colour: the leading
 * circle of a category row in the pickers and Settings → Categories. Decorative:
 * the row's own label names the category.
 */
@Composable
fun CategoryAvatar(
    category: CategoryEntity,
    modifier: Modifier = Modifier,
    size: Dp = Dimensions.Icon.avatar
) {
    val alpha = Dimensions.Alpha.categoryTint
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(CategoryMapping.colorFor(category.name).copy(alpha = alpha)),
        contentAlignment = Alignment.Center
    ) {
        val choice = CategoryIconLibrary.parse(category.icon)
        if (choice is CategoryIconLibrary.Choice.Emoji) {
            EmojiGlyph(choice.emoji, size * 0.5f, decorative = true)
        } else {
            CategoryIcon(
                category = category.name,
                size = size * 0.5f,
                washAlpha = alpha,
                decorative = true,
                icon = (choice as? CategoryIconLibrary.Choice.Vector)?.icon?.vector
            )
        }
    }
}
