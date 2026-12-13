package com.pennywiseai.tracker.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.toShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.ui.icons.BrandIcons
import com.pennywiseai.tracker.ui.icons.CategoryMapping
import com.pennywiseai.tracker.ui.icons.IconProvider
import com.pennywiseai.tracker.ui.icons.IconResource
import com.pennywiseai.tracker.ui.icons.isValidCategoryOverride
import com.pennywiseai.tracker.ui.icons.categoryLabel

/**
 * Displays a brand icon with intelligent fallback
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun BrandIcon(
    merchantName: String,
    category: String? = null,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    showBackground: Boolean = true
) {
    val iconResource = IconProvider.getTransactionIcon(merchantName, category)

    val backgroundColor = if (category.isValidCategoryOverride()
        && iconResource !is IconResource.DrawableResource
    ) {
        when (iconResource) {
            is IconResource.VectorIcon -> iconResource.tint
            is IconResource.Emoji -> iconResource.tint
            is IconResource.DrawableResource -> MaterialTheme.colorScheme.surfaceVariant
        }
    } else {
        val brandColor = BrandIcons.getBrandColor(merchantName)
        brandColor?.let { Color(it.toColorInt()) }
            ?: MaterialTheme.colorScheme.surfaceVariant
    }
    
    Box(
        modifier = modifier
            .size(size)
            .then(
                if (showBackground) {
                    Modifier
                        .clip(MaterialShapes.Cookie9Sided.toShape())
                        .background(backgroundColor)
                        .padding(8.dp)
                } else {
                    Modifier
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        val isLightBg = androidx.core.graphics.ColorUtils.calculateLuminance(backgroundColor.toArgb()) > 0.5
        val contentColor = if (isLightBg) Color.Black else Color.White
        when (iconResource) {
            is IconResource.DrawableResource -> {
                // Brand logo from drawable
                Image(
                    painter = painterResource(id = iconResource.resId),
                    contentDescription = merchantName,
                    modifier = Modifier.fillMaxSize()
                )
            }
            is IconResource.VectorIcon -> {
                // Category icon fallback
                Icon(
                    imageVector = iconResource.icon,
                    contentDescription = merchantName,
                    tint = if (showBackground) contentColor else iconResource.tint,
                    modifier = Modifier.fillMaxSize()
                )
            }
            is IconResource.Emoji -> EmojiGlyph(iconResource.emoji, size * 0.5f, color = contentColor)
        }
    }
}

/**
 * Letter avatar for merchants without icons
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LetterAvatar(
    merchantName: String,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp
) {
    val letter = merchantName.firstOrNull()?.uppercase() ?: "?"
    val backgroundColor = BrandIcons.getBrandColor(merchantName)?.let { 
        Color(it.toColorInt()) 
    } ?: generateColorFromString(merchantName)
    
    val isLightBg = androidx.core.graphics.ColorUtils.calculateLuminance(backgroundColor.toArgb()) > 0.5
    val contentColor = if (isLightBg) Color.Black else Color.White
    Box(
        modifier = modifier
            .size(size)
            .clip(MaterialShapes.Cookie9Sided.toShape())
            .background(backgroundColor),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = letter,
            color = contentColor,
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.bodyLarge
        )
    }
}

/**
 * Category icon with consistent styling
 */
@Composable
fun CategoryIcon(
    category: String,
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    tint: Color? = null
) {
    CategoryMapping.emojiFor(category)?.let { emoji ->
        Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
            EmojiGlyph(emoji, size * 0.8f)
        }
        return
    }
    val categoryInfo = CategoryMapping.categories[category]
    if (categoryInfo != null) {
        Icon(
            imageVector = categoryInfo.icon,
            contentDescription = categoryLabel(category),
            tint = tint ?: CategoryMapping.colorFor(category),
            modifier = modifier.size(size)
        )
    } else {
        val letter = category.trim().firstOrNull()?.uppercase()
        if (letter != null) {
            Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
                Text(
                    text = letter,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = tint ?: CategoryMapping.colorFor(category)
                )
            }
        } else {
            val fallback = CategoryMapping.categories["Others"]!!
            Icon(
                imageVector = fallback.icon,
                contentDescription = categoryLabel(category),
                tint = tint ?: CategoryMapping.colorFor(category),
                modifier = modifier.size(size)
            )
        }
    }
}

/** An emoji drawn at a font size that fills [box] like a glyph would (#760). */
@Composable
fun EmojiGlyph(emoji: String, box: Dp, color: Color = Color.Unspecified) {
    val fontSize = with(LocalDensity.current) { box.toSp() }
    Text(
        text = emoji,
        fontSize = fontSize,
        lineHeight = fontSize,
        color = color,
        maxLines = 1,
        softWrap = false,
        textAlign = TextAlign.Center
    )
}

/**
 * Utility function to generate consistent colors from strings
 */
private fun generateColorFromString(str: String): Color {
    val colors = listOf(
        Color(0xFF6750A4), // Material Purple
        Color(0xFF0061A4), // Material Blue
        Color(0xFF006D40), // Material Green
        Color(0xFFB3261E), // Material Red
        Color(0xFF9A4521), // Material Orange
        Color(0xFF6D4C41), // Material Brown
        Color(0xFF455A64), // Material Blue Grey
        Color(0xFF5E35B1), // Deep Purple
        Color(0xFF43A047), // Green
        Color(0xFFE53935), // Red
    )
    
    val hash = str.hashCode()
    return colors[Math.abs(hash) % colors.size]
}

/**
 * Extension to convert hex string to Color Int
 */
private fun String.toColorInt(): Int {
    // Remove # if present and parse hex
    val hex = this.removePrefix("#")
    return android.graphics.Color.parseColor("#$hex")
}

/** Checks whether a single grapheme cluster contains an emoji codepoint. */
fun isEmoji(grapheme: String): Boolean {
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

/** Extracts the first user-perceived emoji from [text], or null if none found. */
fun extractFirstEmoji(text: String): String? {
    if (text.isEmpty()) return null
    val it = java.text.BreakIterator.getCharacterInstance()
    it.setText(text)
    var start = it.first()
    var end = it.next()
    while (end != java.text.BreakIterator.DONE) {
        val grapheme = text.substring(start, end)
        if (isEmoji(grapheme)) return grapheme
        start = end
        end = it.next()
    }
    return null
}
