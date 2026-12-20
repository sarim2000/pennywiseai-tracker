package com.pennywiseai.tracker.presentation.about

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import com.pennywiseai.tracker.ui.theme.isDarkTheme
import androidx.navigation3.runtime.NavKey
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.toShape
import com.pennywiseai.tracker.BuildConfig
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.navigation.OpenSourceAndBeancount
import com.pennywiseai.tracker.presentation.paywall.UpgradeSheet
import com.pennywiseai.tracker.ui.components.CustomTitleTopAppBar
import com.pennywiseai.tracker.ui.components.PennyWiseScaffold
import com.pennywiseai.tracker.ui.components.SupportDevelopmentDialog
import com.pennywiseai.tracker.ui.components.cards.GroupedList
import com.pennywiseai.tracker.ui.components.cards.GroupedRow
import com.pennywiseai.tracker.ui.components.cards.IconTile
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.RowLabels
import com.pennywiseai.tracker.ui.components.cards.SectionHeaderV2
import com.pennywiseai.tracker.ui.effects.TurningShape
import com.pennywiseai.tracker.ui.effects.reveal
import com.pennywiseai.tracker.ui.effects.springClick
import com.pennywiseai.tracker.ui.effects.tonal
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

private val GITHUB_RELEASES_URL = "${com.pennywiseai.tracker.core.Constants.Links.GITHUB_URL}/releases"

private data class BadgeInfo(
    val label: String,
    val icon: ImageVector,
    val color: Color
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(
    onNavigateBack: () -> Unit,
    onNavigate: (NavKey) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val hazeState = remember { HazeState() }
    val isFdroid = BuildConfig.IS_FDROID_BUILD
    var showSupportDialog by remember { mutableStateOf(false) }
    var showUpgradeSheet by remember { mutableStateOf(false) }
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    PennyWiseScaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        customTopBar = {
            CustomTitleTopAppBar(
                scrollBehaviorSmall = scrollBehavior,
                scrollBehaviorLarge = scrollBehavior,
                title = stringResource(R.string.settings_about_title),
                hasBackButton = true,
                navigationContent = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.appearance_back)
                        )
                    }
                },
                hazeState = hazeState
            )
        }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(hazeState)
                .padding(paddingValues),
            contentPadding = PaddingValues(
                horizontal = Dimensions.Padding.content,
                vertical = Spacing.md
            ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.lg)
        ) {
            // ── Hero Section with Privacy Coin Emblem ──
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .reveal(0),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    PrivacyCoin(
                        onClick = {
                            val intent = Intent(
                                Intent.ACTION_VIEW,
                                Uri.parse(com.pennywiseai.tracker.core.Constants.Links.WEB_SITE_URL)
                            )
                            context.startActivity(intent)
                        }
                    )

                    Spacer(modifier = Modifier.height(Spacing.md))

                    Text(
                        text = stringResource(R.string.about_hero_title),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold
                    )

                    Text(
                        text = stringResource(R.string.about_hero_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.xs)
                    )
                }
            }

            // ── Core Privacy & Open Source Highlights Card ──
            item {
                val isDark = isDarkTheme()
                val cardBg = if (isDark) {
                    Color.White.copy(alpha = 0.08f)
                } else {
                    Color.Black.copy(alpha = 0.05f)
                }

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .reveal(1)
                        .clip(RoundedCornerShape(20.dp))
                        .clickable { onNavigate(OpenSourceAndBeancount) },
                    shape = RoundedCornerShape(20.dp),
                    color = cardBg
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.md, vertical = Spacing.md),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                        ) {
                            val points = listOf(
                                "100% Private",
                                "Fully Open Source",
                                "Beancount Support"
                            )
                            points.forEach { point ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = null,
                                        tint = Color(0xFF22C55E),
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = point,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }

                        VerticalDivider(
                            modifier = Modifier
                                .height(64.dp)
                                .padding(horizontal = Spacing.sm),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.widthIn(max = 110.dp)
                        ) {
                            Text(
                                text = "Tap here to\nknow more",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                textAlign = TextAlign.Center
                            )
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            // ── What's New ──
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .reveal(2)
                ) {
                    GroupedList {
                        GroupedRow(
                            position = ListItemPosition.Single,
                            onClick = {
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(GITHUB_RELEASES_URL))
                                context.startActivity(intent)
                            }
                        ) {
                            IconTile(
                                icon = Icons.Default.NewReleases,
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentColor = MaterialTheme.colorScheme.tertiary
                            )
                            RowLabels(
                                title = stringResource(R.string.about_releases),
                                subtitle = stringResource(R.string.about_releases_desc)
                            )
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, null, modifier = Modifier.size(Dimensions.Icon.inline))
                        }
                    }
                }
            }

            // ── Support PennyWise ──
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .reveal(3)
                ) {
                    SectionHeaderV2(title = stringResource(R.string.about_support_section))
                    GroupedList {
                        GroupedRow(
                            position = ListItemPosition.Single,
                            onClick = {
                                if (isFdroid) {
                                    showSupportDialog = true
                                } else {
                                    showUpgradeSheet = true
                                }
                            }
                        ) {
                            IconTile(
                                icon = Icons.Default.Favorite,
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            RowLabels(
                                title = stringResource(R.string.about_support_tip_title)
                            )
                            Icon(Icons.Default.ChevronRight, null, modifier = Modifier.size(Dimensions.Icon.inline))
                        }
                    }
                }
            }

            // ── System & Diagnostics ──
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .reveal(4)
                ) {
                    SectionHeaderV2(title = stringResource(R.string.about_diagnostics_section))
                    GroupedList {
                        GroupedRow(position = ListItemPosition.Top) {
                            IconTile(Icons.Default.Info, MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.onSurfaceVariant)
                            RowLabels(title = stringResource(R.string.about_diagnostics_version), subtitle = "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                        }
                        GroupedRow(position = ListItemPosition.Middle) {
                            IconTile(Icons.Default.Build, MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.onSurfaceVariant)
                            RowLabels(title = stringResource(R.string.about_diagnostics_flavor), subtitle = if (isFdroid) "Free - non Google" else "Google Play Standard")
                        }
                        GroupedRow(position = ListItemPosition.Middle) {
                            IconTile(Icons.Default.Android, MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.onSurfaceVariant)
                            RowLabels(title = stringResource(R.string.about_diagnostics_sdk), subtitle = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                        }
                        GroupedRow(position = ListItemPosition.Bottom) {
                            IconTile(Icons.Default.Source, MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.onSurfaceVariant)
                            RowLabels(
                                title = stringResource(R.string.about_diagnostics_upstream_base),
                                subtitle = "PennyWise v${BuildConfig.UPSTREAM_BASE_VERSION} (${BuildConfig.UPSTREAM_BASE_COMMIT})"
                            )
                        }
                    }
                }
            }

            // ── Footer ──
            item {
                Text(
                    text = stringResource(R.string.about_footer_made_with),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = Spacing.md, bottom = Spacing.xl)
                )
            }
        }
    }

    if (showSupportDialog) {
        SupportDevelopmentDialog(onDismiss = { showSupportDialog = false })
    }

    if (showUpgradeSheet) {
        UpgradeSheet(onDismiss = { showUpgradeSheet = false })
    }
}

/**
 * Privacy Shield Coin Emblem, surrounded by orbiting highlight badges
 * and a slowly rotating decorative halo.
 */
@Composable
private fun PrivacyCoin(onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme

    val spin by rememberInfiniteTransition(label = "halo_spin").animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(26_000, easing = LinearEasing)),
        label = "spin"
    )

    val orbitingBadges = remember {
        listOf(
            BadgeInfo("Open Source", Icons.Default.Code, Color(0xFFEAB308)),
            BadgeInfo("Private", Icons.Default.Security, Color(0xFF10B981)),
            BadgeInfo("Fast", Icons.Default.Bolt, Color(0xFF3B82F6))
        )
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier.size(240.dp, 180.dp),
            contentAlignment = Alignment.Center
        ) {
            // Rotating burst halo behind coin
            TurningShape(
                shape = androidx.compose.material3.MaterialShapes.Cookie12Sided,
                color = cs.primary.copy(alpha = 0.15f),
                size = 160.dp,
                periodMs = 32_000
            )

            // Orbiting badges
            orbitingBadges.forEachIndexed { index, badge ->
                val (bg, fg) = tonal(badge.color, isDark = true)
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .graphicsLayer {
                            val angle = Math.toRadians((spin * 1.5 + index * 120.0))
                            translationX = (cos(angle) * 98.dp.toPx()).toFloat()
                            translationY = (sin(angle) * 62.dp.toPx()).toFloat()
                            val depth = sin(angle).toFloat()
                            val scale = 0.85f + 0.2f * depth
                            scaleX = scale
                            scaleY = scale
                            alpha = 0.65f + 0.35f * depth
                        }
                        .clip(CircleShape)
                        .background(bg),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(badge.icon, contentDescription = badge.label, modifier = Modifier.size(18.dp), tint = fg)
                }
            }

            // Autocent Emblem — opens the guide website on tap
            Box(
                modifier = Modifier
                    .size(118.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onClick),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    painter = painterResource(id = R.drawable.autocent_logo),
                    contentDescription = com.pennywiseai.tracker.core.Constants.Brand.APP_NAME,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}
