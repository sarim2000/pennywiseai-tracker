package com.pennywiseai.tracker.presentation.about

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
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

private const val GITHUB_REPO_URL = com.pennywiseai.tracker.core.Constants.Links.GITHUB_URL
private const val BEANCOUNT_GITHUB_URL = "https://github.com/beancount/beancount"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpenSourceAndBeancountScreen(
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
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
                title = "Open Source & Beancount",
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
            // Header introduction
            Text(
                text = "Privacy & Accounting Standards",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.reveal(0)
            )

            // Section 1: What does Open Source mean?
            InfoSectionCard(
                title = "What does Open Source mean?",
                icon = Icons.Default.Code,
                accentColor = Color(0xFFA855F7), // Purple
                description = "Open source means the complete code of the application is public and transparent for anyone to inspect. In personal finance, open source is the only true way to guarantee 100% privacy — you don't have to take our word for it because anyone can audit the code to verify that no ads, trackers, or telemetry exist and that every network connection (such as optional Email Sync or Google Drive backup) is strictly user-controlled.",
                linkText = "View ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME} on GitHub",
                linkUrl = GITHUB_REPO_URL,
                onLinkClick = {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(GITHUB_REPO_URL))
                    context.startActivity(intent)
                },
                modifier = Modifier.reveal(1)
            )

            // Section 2: What is Beancount?
            InfoSectionCard(
                title = "What is Beancount?",
                icon = Icons.Default.AccountBalanceWallet,
                accentColor = Color(0xFF10B981), // Emerald Green
                description = "Beancount is a modern, plain-text double-entry bookkeeping system used by finance enthusiasts and engineers worldwide. It records financial events in human-readable plain text files that will remain accessible for decades, completely immune to proprietary app shutdowns or vendor lock-in. ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME} lets you effortlessly export clean Beancount records, giving you lifelong freedom, total mathematical accuracy, and full ownership of your financial history.",
                linkText = "Explore Beancount on GitHub",
                linkUrl = BEANCOUNT_GITHUB_URL,
                onLinkClick = {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(BEANCOUNT_GITHUB_URL))
                    context.startActivity(intent)
                },
                modifier = Modifier.reveal(2)
            )

            Spacer(modifier = Modifier.height(Spacing.md))
        }
    }
}

@Composable
private fun InfoSectionCard(
    title: String,
    icon: ImageVector,
    accentColor: Color,
    description: String,
    linkText: String,
    linkUrl: String,
    onLinkClick: () -> Unit,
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
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(iconBg),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = iconFg,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = MaterialTheme.typography.bodyLarge.lineHeight
            )

            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                thickness = 1.dp
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onLinkClick)
                    .padding(vertical = Spacing.xs, horizontal = Spacing.xxs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = linkText,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(Dimensions.Icon.inline)
                )
            }
        }
    }
}
