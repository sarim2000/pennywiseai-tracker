package com.pennywiseai.tracker.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.icons.categoryLabel
import com.pennywiseai.tracker.ui.icons.CategoryMapping

/**
 * A composable that displays a category with its icon (or emoji glyph) or colored dot indicator.
 * Used in dropdowns, transaction lists, and anywhere categories are displayed.
 */
@Composable
fun CategoryChip(
    category: CategoryEntity,
    modifier: Modifier = Modifier,
    showText: Boolean = true,
    iconSize: Dp = 20.dp
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start
    ) {
        val emoji = category.icon?.takeIf { it.isNotBlank() } ?: CategoryMapping.emojiFor(category.name)
        val builtinInfo = CategoryMapping.categories[category.name]
        val parsedColor = parseColor(category.color, MaterialTheme.colorScheme.onSurfaceVariant)
        if (emoji != null) {
            Box(modifier = Modifier.padding(end = if (showText) Spacing.sm else 0.dp)) {
                EmojiGlyph(emoji, iconSize)
            }
        } else if (builtinInfo != null) {
            Icon(
                imageVector = builtinInfo.icon,
                contentDescription = null,
                tint = parsedColor,
                modifier = Modifier
                    .padding(end = if (showText) Spacing.sm else 0.dp)
                    .size(iconSize)
            )
        } else {
            val letter = category.name.trim().firstOrNull()?.uppercase()
            if (letter != null) {
                Box(
                    modifier = Modifier
                        .padding(end = if (showText) Spacing.sm else 0.dp)
                        .size(iconSize),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = letter,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = parsedColor
                    )
                }
            } else {
                CategoryDot(
                    color = category.color,
                    modifier = Modifier.padding(end = if (showText) Spacing.sm else 0.dp)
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
 * A simple colored dot indicator for a category.
 */
@Composable
fun CategoryDot(
    color: String,
    modifier: Modifier = Modifier,
    size: Int = 8
) {
    val fallback = MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier = modifier
            .size(size.dp)
            .background(
                color = parseColor(color, fallback),
                shape = CircleShape
            )
    )
}

/**
 * Overload for displaying category by name and color without entity.
 */
@Composable
fun CategoryChip(
    categoryName: String,
    categoryColor: String,
    modifier: Modifier = Modifier,
    showText: Boolean = true,
    iconSize: Dp = 20.dp
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start
    ) {
        val emoji = CategoryMapping.emojiFor(categoryName)
        val builtinInfo = CategoryMapping.categories[categoryName]
        val parsedColor = parseColor(categoryColor, MaterialTheme.colorScheme.onSurfaceVariant)
        if (emoji != null) {
            Box(modifier = Modifier.padding(end = if (showText) Spacing.sm else 0.dp)) {
                EmojiGlyph(emoji, iconSize)
            }
        } else if (builtinInfo != null) {
            Icon(
                imageVector = builtinInfo.icon,
                contentDescription = null,
                tint = parsedColor,
                modifier = Modifier
                    .padding(end = if (showText) Spacing.sm else 0.dp)
                    .size(iconSize)
            )
        } else {
            val letter = categoryName.trim().firstOrNull()?.uppercase()
            if (letter != null) {
                Box(
                    modifier = Modifier
                        .padding(end = if (showText) Spacing.sm else 0.dp)
                        .size(iconSize),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = letter,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = parsedColor
                    )
                }
            } else {
                CategoryDot(
                    color = categoryColor,
                    modifier = Modifier.padding(end = if (showText) Spacing.sm else 0.dp)
                )
            }
        }

        // Category name
        if (showText) {
            Text(
                text = categoryLabel(categoryName),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Helper function to parse color string to Compose Color.
 * Handles hex colors like "#FF0000" or "FF0000".
 */
private fun parseColor(colorString: String, fallback: Color): Color {
    return try {
        val cleanColor = if (colorString.startsWith("#")) colorString else "#$colorString"
        Color(android.graphics.Color.parseColor(cleanColor))
    } catch (e: Exception) {
        fallback
    }
}
