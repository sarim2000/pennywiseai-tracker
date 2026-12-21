package com.pennywiseai.tracker.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.WorkspacePremium
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.bestInk
import com.pennywiseai.tracker.ui.theme.isAppInDarkTheme
import com.pennywiseai.tracker.ui.theme.yellow_accent_dark
import com.pennywiseai.tracker.ui.theme.yellow_dark

/** The user as a tab header's avatar shows them, and where tapping it goes. */
@Immutable
data class TabProfile(
    val name: String,
    val imageUri: String?,
    val backgroundColor: Int,
    val isPro: Boolean = false,
    val onClick: () -> Unit,
)

/**
 * Provided by MainScreen around each tab's own first screen, so its header ends in the
 * avatar that opens Settings. Null everywhere else (pushed screens keep their back arrow).
 */
val LocalTabProfile = staticCompositionLocalOf<TabProfile?> { null }

/** The avatar at the end of a tab's header, in an Expressive cookie shape. Draws nothing off a tab root. */
@Composable
fun TabProfileButton(modifier: Modifier = Modifier) {
    val profile = LocalTabProfile.current ?: return
    // The margin sits outside the avatar (inside, it squeezed the picture). With a bar's own
    // 4dp end inset the avatar's edge lines up with the screen's 16dp content margin.
    Box(modifier.padding(end = Spacing.sm)) {
        ProfileAvatar(
            name = profile.name,
            imageUri = profile.imageUri,
            backgroundColor = profile.backgroundColor,
            size = Dimensions.Icon.avatar,
            shape = MaterialShapes.Cookie9Sided.toShape(),
            onClick = profile.onClick,
            isPro = profile.isPro,
        )
    }
}

/** The user's picture, chosen avatar, or initials, clipped to [shape]. */
@Composable
fun ProfileAvatar(
    name: String,
    imageUri: String?,
    backgroundColor: Int,
    size: Dp,
    shape: Shape,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    /** The initials' style when there is no picture; a big avatar passes a bigger one. */
    initialsStyle: TextStyle = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
    /** A small gold badge on the corner: the Pro mark that stays when a header collapses. */
    isPro: Boolean = false,
) {
    val fill = if (backgroundColor != 0) Color(backgroundColor) else MaterialTheme.colorScheme.primaryContainer
    // A picked colour has no on* role of its own.
    val ink = if (backgroundColor != 0) fill.bestInk() else MaterialTheme.colorScheme.onPrimaryContainer
    val target = if (onClick != null) {
        val label = stringResource(R.string.settings_title)
        Modifier
            .defaultMinSize(Dimensions.Component.minTouchTarget, Dimensions.Component.minTouchTarget)
            .clip(shape)
            .clickable(role = Role.Button, onClick = onClick)
            .clearAndSetSemantics { contentDescription = label }
    } else Modifier
    if (isPro) {
        // Outside the tap target: that one is clipped to the avatar's shape, and would cut the badge.
        Box(contentAlignment = Alignment.Center) {
            ProfileAvatar(name, imageUri, backgroundColor, size, shape, modifier, onClick, initialsStyle)
            ProBadge(avatar = size)
        }
        return
    }
    Box(target, contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(shape)
                .background(fill)
                .then(modifier),
            contentAlignment = Alignment.Center,
        ) {
            val avatarResId = imageUri?.let { AvatarHelper.resolveAvatarDrawable(it) }
            // A photo that won't load (deleted, or a format this Android can't decode) shows initials.
            var photoFailed by remember(imageUri) { mutableStateOf(false) }
            when {
                avatarResId != null -> Image(
                    painter = painterResource(id = avatarResId),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
                imageUri != null && !photoFailed -> AsyncImage(
                    model = imageUri,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    onError = { photoFailed = true },
                )
                else -> {
                    val initials = remember(name) {
                        val parts = name.trim().split("\\s+".toRegex()).filter { it.isNotEmpty() }
                        if (parts.size >= 2) "${parts.first().first()}${parts.last().first()}".uppercase()
                        else name.trim().take(2).uppercase()
                    }
                    Text(
                        text = initials,
                        style = initialsStyle,
                        color = ink,
                    )
                }
            }
        }
    }
}

/** Sits on the avatar's bottom-end corner, drawn over it, ringed in the page colour. */
@Composable
private fun ProBadge(avatar: Dp, modifier: Modifier = Modifier) {
    val dark = isAppInDarkTheme()
    val gold = if (dark) yellow_accent_dark else yellow_dark
    // The dark one of the pair in either theme: the light page colour is too faint on gold.
    val glyph = with(MaterialTheme.colorScheme) { if (dark) background else onBackground }
    Box(modifier.size(avatar), contentAlignment = Alignment.BottomEnd) {
        Icon(
            Icons.Default.WorkspacePremium,
            contentDescription = null,
            tint = glyph,
            // Kept inside the avatar's bounds: a parent that clips (the collapsed Home bar) would crop it.
            modifier = Modifier
                .size(avatar * 0.45f)
                .background(MaterialTheme.colorScheme.background, CircleShape)
                .padding(1.5.dp)
                .background(gold, CircleShape)
                .padding(1.5.dp),
        )
    }
}
