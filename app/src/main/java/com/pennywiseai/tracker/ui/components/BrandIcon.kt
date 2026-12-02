package com.pennywiseai.tracker.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.ui.icons.BrandIcons
import com.pennywiseai.tracker.ui.icons.CategoryMapping
import com.pennywiseai.tracker.ui.icons.IconProvider
import com.pennywiseai.tracker.ui.icons.IconResource
import com.pennywiseai.tracker.ui.icons.categoryLabel
import com.pennywiseai.tracker.ui.icons.isValidCategoryOverride
import com.pennywiseai.tracker.ui.theme.GRAPHIC_CONTRAST
import com.pennywiseai.tracker.ui.theme.bestInk
import com.pennywiseai.tracker.ui.theme.inkOnWash
import com.pennywiseai.tracker.ui.theme.neutralSurfaces
import com.pennywiseai.tracker.ui.theme.readableOn

private val BrandLogoShape = RoundedCornerShape(percent = 20)

@Composable
internal fun BrandLogo(
    @DrawableRes resId: Int,
    contentDescription: String?,
    modifier: Modifier = Modifier,
) {
    val painter = painterResource(resId)
    val intrinsicSize = painter.intrinsicSize
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Image(
            painter = painter,
            contentDescription = contentDescription,
            // Fit the drawable before clipping so rectangular logos get rounded corners too.
            modifier = Modifier
                .aspectRatio(intrinsicSize.width / intrinsicSize.height)
                .clip(BrandLogoShape),
        )
    }
}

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

    val backgroundColor = if (category.isValidCategoryOverride() &&
        iconResource !is IconResource.DrawableResource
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
        when (iconResource) {
            is IconResource.DrawableResource -> {
                // Brand logo from drawable
                BrandLogo(
                    resId = iconResource.resId,
                    contentDescription = merchantName,
                    modifier = Modifier.fillMaxSize()
                )
            }
            is IconResource.VectorIcon -> {
                // Category icon fallback
                Icon(
                    imageVector = iconResource.icon,
                    contentDescription = merchantName,
                    // Bare, the category hue is the glyph's only ink: keep the hue, reach 3:1.
                    tint = if (showBackground) {
                        backgroundColor.bestInk()
                    } else {
                        iconResource.tint.readableOn(MaterialTheme.colorScheme.neutralSurfaces, GRAPHIC_CONTRAST)
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
            is IconResource.Emoji -> EmojiGlyph(iconResource.emoji, size * 0.5f)
        }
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
    tint: Color? = null,
    // Set when the icon sits on an [washAlpha] wash of its own category colour.
    washAlpha: Float? = null,
    // True beside a label that already names the category, so TalkBack says it once.
    decorative: Boolean = false,
    // The category's own picked icon, when the caller holds its row; otherwise read from the mirror.
    icon: ImageVector? = null
) {
    if (icon == null) CategoryMapping.emojiFor(category)?.let { emoji ->
        // TalkBack says the category's name, like the icon below, not the emoji's.
        val label = if (decorative) null else categoryLabel(category)
        Box(
            modifier = modifier.size(size).clearAndSetSemantics { label?.let { contentDescription = it } },
            contentAlignment = Alignment.Center
        ) {
            EmojiGlyph(emoji, size * 0.8f)
        }
        return
    }
    val vector = icon
        ?: CategoryMapping.pickedIconFor(category)
        ?: (CategoryMapping.categories[category] ?: CategoryMapping.categories["Others"]!!).icon

    Icon(
        imageVector = vector,
        contentDescription = if (decorative) null else categoryLabel(category),
        // A caller's tint owns its fill; otherwise the category hue must read at 3:1 on its
        // own wash, or bare on any surface.
        tint = tint ?: CategoryMapping.colorFor(category).let { hue ->
            if (washAlpha != null) {
                MaterialTheme.colorScheme.inkOnWash(hue, washAlpha, GRAPHIC_CONTRAST)
            } else {
                hue.readableOn(MaterialTheme.colorScheme.neutralSurfaces, GRAPHIC_CONTRAST)
            }
        },
        modifier = modifier.size(size)
    )
}

/**
 * An emoji drawn at a font size that fills [box] like a glyph would (#760).
 * [decorative]: silent for TalkBack, beside a label that already names it.
 */
@Composable
fun EmojiGlyph(emoji: String, box: Dp, decorative: Boolean = false) {
    val fontSize = with(LocalDensity.current) { box.toSp() }
    Text(
        text = emoji,
        modifier = if (decorative) Modifier.clearAndSetSemantics {} else Modifier,
        fontSize = fontSize,
        lineHeight = fontSize,
        maxLines = 1,
        softWrap = false,
        textAlign = TextAlign.Center
    )
}

/**
 * Extension to convert hex string to Color Int
 */
private fun String.toColorInt(): Int {
    // Remove # if present and parse hex
    val hex = this.removePrefix("#")
    return android.graphics.Color.parseColor("#$hex")
}
