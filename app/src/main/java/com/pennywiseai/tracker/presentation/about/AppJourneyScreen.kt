package com.pennywiseai.tracker.presentation.about

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.core.Constants
import com.pennywiseai.tracker.ui.components.CustomTitleTopAppBar
import com.pennywiseai.tracker.ui.components.PennyWiseScaffold
import com.pennywiseai.tracker.ui.effects.overScrollVertical
import com.pennywiseai.tracker.ui.effects.reveal
import com.pennywiseai.tracker.ui.effects.tonal
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppJourneyScreen(
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hazeState = remember { HazeState() }
    val isDark = isSystemInDarkTheme()
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    PennyWiseScaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        customTopBar = {
            CustomTitleTopAppBar(
                scrollBehaviorSmall = scrollBehavior,
                scrollBehaviorLarge = scrollBehavior,
                title = stringResource(R.string.about_journey_title),
                hasBackButton = true,
                navigationContent = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.app_journey_back),
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                },
                hazeState = hazeState
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(hazeState)
                .overScrollVertical()
                .verticalScroll(rememberScrollState())
                .padding(paddingValues)
                .padding(Dimensions.Padding.content),
            verticalArrangement = Arrangement.spacedBy(Spacing.lg)
        ) {
            // Hero section
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .reveal(0),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                Text(
                    text = stringResource(R.string.app_journey_hero_title, Constants.Brand.APP_NAME),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }

            JourneyChapterCard(
                title = stringResource(R.string.app_journey_missing_title),
                icon = Icons.Default.Lock,
                accentColor = Color(0xFFEF4444),
                content = stringResource(R.string.app_journey_missing_body),
                modifier = Modifier.reveal(1)
            )

            JourneyChapterCard(
                title = stringResource(R.string.app_journey_pennywise_title),
                icon = Icons.Default.Explore,
                accentColor = Color(0xFF10B981),
                content = stringResource(R.string.app_journey_pennywise_body, Constants.Brand.APP_NAME),
                modifier = Modifier.reveal(2)
            )
            val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
            TextButton(
                onClick = { uriHandler.openUri("https://github.com/sarim2000/pennywiseai-tracker") },
                modifier = Modifier.align(Alignment.Start)
            ) {
                Text("Check out PennyWise on GitHub ↗")
            }

            JourneyChapterCard(
                title = stringResource(R.string.app_journey_name_title, Constants.Brand.APP_NAME),
                icon = Icons.Default.AutoAwesome,
                accentColor = Color(0xFF3B82F6),
                content = stringResource(R.string.app_journey_name_body),
                modifier = Modifier.reveal(3)
            )

            JourneyChapterCard(
                title = stringResource(R.string.app_journey_ai_title),
                icon = Icons.Default.Favorite,
                accentColor = Color(0xFFF59E0B),
                content = stringResource(R.string.app_journey_ai_body, Constants.Brand.APP_NAME),
                modifier = Modifier.reveal(4)
            )

            Spacer(modifier = Modifier.height(Spacing.md))
        }
    }
}

@Composable
private fun JourneyChapterCard(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    accentColor: Color,
    content: String,
    modifier: Modifier = Modifier
) {
    val isDark = isSystemInDarkTheme()
    val (iconBg, iconFg) = tonal(accentColor, isDark)
    val cardBg = if (isDark) {
        MaterialTheme.colorScheme.surfaceContainerLow
    } else {
        MaterialTheme.colorScheme.surfaceContainerLowest
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = cardBg,
        tonalElevation = 2.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(iconBg),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconFg,
                    modifier = Modifier.size(20.dp)
                )
            }

            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )

            Text(
                text = content,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = MaterialTheme.typography.bodyLarge.lineHeight
            )
        }
    }
}
