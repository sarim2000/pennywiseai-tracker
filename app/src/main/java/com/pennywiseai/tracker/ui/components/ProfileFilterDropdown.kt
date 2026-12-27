package com.pennywiseai.tracker.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.ManageAccounts
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.domain.model.seededNameRes
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.inkOnWash
import com.pennywiseai.tracker.ui.theme.readableOn

/** Every profile, in list order, so a row can name its own without each screen loading them. */
val LocalProfiles = staticCompositionLocalOf<List<ProfileEntity>> { emptyList() }

/** Picks a profile. "All Accounts" comes first unless [showAll] is off; [onManage] adds "Manage profiles" last. */
@Composable
fun ProfileFilterDropdown(
    expanded: Boolean,
    profiles: List<ProfileEntity>,
    selectedProfileId: Long?,
    onProfileSelected: (Long?) -> Unit,
    onDismiss: () -> Unit,
    showAll: Boolean = true,
    onManage: (() -> Unit)? = null
) {
    val options = if (showAll) listOf(null) + profiles else profiles
    DropdownMenu(
        shape = MaterialTheme.shapes.large,
        expanded = expanded,
        onDismissRequest = onDismiss
    ) {
        options.forEachIndexed { index, profile ->
            SelectableDropdownMenuItem(
                selected = selectedProfileId == profile?.id,
                text = {
                    Text(
                        profile?.displayName() ?: stringResource(R.string.profile_filter_all_accounts),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                onClick = {
                    onProfileSelected(profile?.id)
                    onDismiss()
                },
                shapes = MenuDefaults.itemShape(index, options.size),
                colors = MenuDefaults.selectableItemColors(containerColor = Color.Transparent),
                leadingIcon = { ProfileFilterIcon(profile, Dimensions.Icon.medium) },
                selectedLeadingIcon = { Icon(imageVector = Icons.Filled.Check, contentDescription = null) }
            )
        }
        if (onManage != null) {
            HorizontalDivider(Modifier.padding(vertical = Spacing.xs))
            DropdownMenuItem(
                text = { Text(stringResource(R.string.profiles_manage)) },
                onClick = {
                    onDismiss()
                    onManage()
                },
                leadingIcon = { Icon(Icons.Outlined.ManageAccounts, contentDescription = null) }
            )
        }
    }
}

/** This profile's name as the user should see it. Edit fields keep [ProfileEntity.name]. */
@Composable
fun ProfileEntity.displayName(): String = seededNameRes()?.let { stringResource(it) } ?: name

/** A profile's first letter on a wash of its colour. Decorative: its name is always beside it or said by the control. */
@Composable
fun ProfileBadge(profile: ProfileEntity, size: Dp, modifier: Modifier = Modifier) {
    val color = profile.colorHex.toColorOr(MaterialTheme.colorScheme.primary)
    val letter = profile.displayName().trim().let { name -> if (name.isEmpty()) "?" else name.substring(0, name.offsetByCodePoints(0, 1)).uppercase() }
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(color.copy(alpha = Dimensions.Alpha.categoryTint))
            .clearAndSetSemantics { },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = letter,
            style = if (size >= Dimensions.Icon.list) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.inkOnWash(color, Dimensions.Alpha.categoryTint)
        )
    }
}

/** What a profile switch shows: the chosen [profile]'s badge, or a bank for all of them. */
@Composable
fun ProfileFilterIcon(profile: ProfileEntity?, size: Dp, tint: Color = LocalContentColor.current) {
    if (profile != null) {
        ProfileBadge(profile, size)
    } else {
        Icon(Icons.Outlined.AccountBalance, contentDescription = null, modifier = Modifier.size(size), tint = tint)
    }
}

/** The profile's name on a wash of its colour, beside an account's name. [rowFill]: the row's fill, when it isn't a neutral surface. */
@Composable
fun ProfileTag(profile: ProfileEntity, modifier: Modifier = Modifier, rowFill: Color? = null) {
    val color = profile.colorHex.toColorOr(MaterialTheme.colorScheme.primary)
    val wash = color.copy(alpha = Dimensions.Alpha.categoryTint)
    Text(
        text = profile.displayName(),
        style = MaterialTheme.typography.labelSmall,
        color = rowFill?.let { color.readableOn(listOf(wash.compositeOver(it))) }
            ?: MaterialTheme.colorScheme.inkOnWash(color, Dimensions.Alpha.categoryTint),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .widthIn(max = Dimensions.Component.profileTagMaxWidth)
            .clip(MaterialTheme.shapes.small)
            .background(wash)
            .padding(horizontal = Spacing.xs, vertical = Spacing.xxs)
    )
}
