package com.pennywiseai.tracker.ui.components

import com.pennywiseai.tracker.utils.AppDates

import androidx.compose.ui.res.pluralStringResource
import com.pennywiseai.tracker.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.yellow_dark
import coil3.compose.AsyncImage
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.ChronoUnit

@Composable
fun GreetingCard(
    modifier: Modifier = Modifier,
    userName: String = "User",
    profileImageUri: String? = null,
    profileBackgroundColor: Int = 0,
    onAvatarClick: () -> Unit = {},
    onMenuClick: () -> Unit = {},
    // Shows an Add button when set (the floating nav bar docks Sync instead
    // of Home keeping an Add FAB).
    onAddClick: (() -> Unit)? = null,
    profiles: List<ProfileEntity> = emptyList(),
    selectedProfileId: Long? = null,
    onProfileSelected: (Long?) -> Unit = {},
    isProEntitled: Boolean = false,
    onUpgradeClick: () -> Unit = {},
    // The last day of the user's current budget cycle. When null, the
    // subtitle falls back to the calendar month's end. The "X days left in
    // <month>" line then tracks the cycle (e.g. "4 days left in October" on
    // Oct 20 with startDay=25, where the cycle ends Oct 24).
    cycleEnd: LocalDate? = null,
    isPrivacyLocked: Boolean = false,
    onLock: (() -> Unit)? = null,
    onUnlock: (() -> Unit)? = null,
    onSecurityClick: (() -> Unit)? = null
) {
    val today = LocalDate.now()
    val (daysLeft, hour) = remember(today, cycleEnd) {
        // Prefer the cycle's end over the calendar month's end so the
        // "X days left" hint lines up with the budget / spending windows.
        val lastDay = cycleEnd ?: today.withDayOfMonth(today.lengthOfMonth())
        ChronoUnit.DAYS.between(today, lastDay).toInt() to LocalTime.now().hour
    }
    val monthName = today.month.getDisplayName(java.time.format.TextStyle.FULL, AppDates.locale())
    val subtitle = when {
        daysLeft == 0 -> stringResource(R.string.greeting_last_day_of_month, monthName)
        daysLeft <= 7 -> pluralStringResource(R.plurals.greeting_days_left_in_month, daysLeft, daysLeft, monthName)
        else -> stringResource(
            when (hour) {
                in 5..11 -> R.string.greeting_good_morning
                in 12..16 -> R.string.greeting_good_afternoon
                in 17..21 -> R.string.greeting_good_evening
                else -> R.string.greeting_good_night
            }
        )
    }

    val avatarBackground = if (profileBackgroundColor != 0) {
        Color(profileBackgroundColor)
    } else {
        MaterialTheme.colorScheme.primaryContainer
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Dimensions.Padding.content, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Profile Avatar wrapped in a "membership ring" — the only Pro signal,
        // no pill, no label. Solid gold = Pro member; dashed gold = free user
        // (reads as "not yet filled / tap to unlock"). For free users tapping
        // opens the upgrade sheet; Pro members tap through to settings.
        val ringColor = yellow_dark
        Box(
            modifier = Modifier
                .size(Dimensions.Icon.avatarLarge)
                // Clip to a circle before clickable so the tap ripple stays
                // within the ring instead of rendering as a square.
                .clip(CircleShape)
                .clickable { onAvatarClick() }
                .drawBehind {
                    val stroke = 2.dp.toPx()
                    val dash = if (!isProEntitled) {
                        PathEffect.dashPathEffect(floatArrayOf(stroke * 2.5f, stroke * 2f), 0f)
                    } else null
                    drawCircle(
                        color = ringColor,
                        radius = (size.minDimension - stroke) / 2f,
                        style = Stroke(width = stroke, pathEffect = dash)
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            Image(
                painter = painterResource(id = R.drawable.share_card_logo),
                contentDescription = com.pennywiseai.tracker.core.Constants.Brand.APP_TAG,
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape),
                contentScale = ContentScale.Crop
            )
        }

        Spacer(modifier = Modifier.width(Spacing.sm))

        // Text Column
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = com.pennywiseai.tracker.core.Constants.Brand.APP_TAG,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.SemiBold
                ),
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Privacy lock button beside profile/bank toggle
        if (onLock != null && onUnlock != null) {
            PrivacyLockIconButton(
                isLocked = isPrivacyLocked,
                onLock = onLock,
                onUnlock = onUnlock,
                onLongClick = onSecurityClick
            )
        }

        // Profile filter button
        if (profiles.isNotEmpty()) {
            var showProfileMenu by remember { mutableStateOf(false) }
            Box {
                IconButton(
                    onClick = { showProfileMenu = true },
                    modifier = Modifier.size(Dimensions.Component.minTouchTarget),
                    shapes = IconButtonDefaults.shapes()
                ) {
                    Icon(
                        imageVector = profileFilterIcon(profiles, selectedProfileId),
                        contentDescription = stringResource(R.string.greeting_profile_filter),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                ProfileFilterDropdown(
                    expanded = showProfileMenu,
                    profiles = profiles,
                    selectedProfileId = selectedProfileId,
                    onProfileSelected = onProfileSelected,
                    onDismiss = { showProfileMenu = false }
                )
            }
        }

        if (onAddClick != null) {
            IconButton(
                onClick = onAddClick,
                modifier = Modifier.size(Dimensions.Component.minTouchTarget),
                shapes = IconButtonDefaults.shapes()
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = stringResource(R.string.home_fab_add),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Menu button — plain IconButton, no circular background
        IconButton(
            onClick = onMenuClick,
            modifier = Modifier.size(Dimensions.Component.minTouchTarget),
            shapes = IconButtonDefaults.shapes()
        ) {
            Icon(
                imageVector = Icons.Default.MoreHoriz,
                contentDescription = stringResource(R.string.greeting_more_options),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

