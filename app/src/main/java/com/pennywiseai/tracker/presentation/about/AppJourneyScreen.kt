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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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
                title = "Who made this?",
                hasBackButton = true,
                navigationContent = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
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
                    text = "The Story Behind ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME}",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "A personal mission to reclaim digital privacy in personal finance.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Chapter 1: The Origin
            JourneyChapterCard(
                chapterNumber = "01",
                title = "Why ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME} Exists",
                icon = Icons.Default.Lock,
                accentColor = Color(0xFFEF4444),
                content = "Most modern expense tracking apps require full access to your bank accounts, upload your transaction history to third-party servers, and often monetize your sensitive financial data with targeted advertisements. ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME} was born out of a desire for something different: a 100% open-source, auditable tracker with zero ads, zero telemetry, and full user control over every network connection.",
                modifier = Modifier.reveal(1)
            )

            // Chapter 2: The Philosophy
            JourneyChapterCard(
                chapterNumber = "02",
                title = "Private by Architecture",
                icon = Icons.Default.AutoAwesome,
                accentColor = Color(0xFF3B82F6),
                content = "${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME} runs SMS parsing and optional local LiteRT-LM AI models directly on your device, while storing your ledger locally in SQLite. Optional network features — such as Email Sync, Google Drive backups, exchange rates, or AI Access — only run when you explicitly configure them, and every line of code is open source for anyone to verify.",
                modifier = Modifier.reveal(2)
            )

            // Chapter 3: The Journey Ahead
            JourneyChapterCard(
                chapterNumber = "03",
                title = "Our Ongoing Journey",
                icon = Icons.Default.Explore,
                accentColor = Color(0xFF10B981),
                content = "This project is continuously evolving with community contributions, expanding bank parsers across dozens of countries, and bringing delightful, fluid animations to personal finance tracking.",
                modifier = Modifier.reveal(3)
            )

            Spacer(modifier = Modifier.height(Spacing.md))
        }
    }
}

@Composable
private fun JourneyChapterCard(
    chapterNumber: String,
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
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

                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    Text(
                        text = "Part $chapterNumber",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = Spacing.sm, vertical = 4.dp)
                    )
                }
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
