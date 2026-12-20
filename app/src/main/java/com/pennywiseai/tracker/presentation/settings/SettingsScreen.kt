package com.pennywiseai.tracker.presentation.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import com.pennywiseai.tracker.ui.theme.isDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Help
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material3.toShape
import androidx.graphics.shapes.RoundedPolygon
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import kotlinx.coroutines.launch
import com.pennywiseai.tracker.BuildConfig
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.navigation.About
import com.pennywiseai.tracker.navigation.AppJourney
import com.pennywiseai.tracker.navigation.Appearance
import com.pennywiseai.tracker.navigation.Faq
import com.pennywiseai.tracker.navigation.SettingsPage
import com.pennywiseai.tracker.navigation.SettingsSection
import com.pennywiseai.tracker.presentation.paywall.UpgradeSheet
import com.pennywiseai.tracker.ui.components.CustomTitleTopAppBar
import com.pennywiseai.tracker.ui.components.PennyWiseScaffold
import com.pennywiseai.tracker.ui.components.PreferenceSwitch
import com.pennywiseai.tracker.ui.components.SupportDevelopmentDialog
import com.pennywiseai.tracker.ui.components.cards.GroupedList
import com.pennywiseai.tracker.ui.components.cards.GroupedRow
import com.pennywiseai.tracker.ui.components.cards.HighlightableSettingRow
import com.pennywiseai.tracker.ui.components.cards.IconTile
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.RowLabels
import com.pennywiseai.tracker.ui.components.cards.SectionHeaderV2
import kotlinx.coroutines.delay
import com.pennywiseai.tracker.ui.effects.TurningShape
import com.pennywiseai.tracker.ui.effects.overScrollVertical
import com.pennywiseai.tracker.ui.effects.reveal
import com.pennywiseai.tracker.ui.effects.springClick
import com.pennywiseai.tracker.ui.effects.tonal
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.viewmodel.ThemeViewModel
import com.pennywiseai.tracker.utils.AmountPrivacy
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

private data class BentoItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val color: Color,
    val shape: RoundedPolygon,
    val onClick: () -> Unit
)

/**
 * Expressive Settings Hub: vibrant Bento grid of colorful rounded rectangles
 * with spring physics, quick toggles, and header typography (#1056).
 */
@Composable
fun SettingsScreen(
    onNavigateBack: () -> Unit,
    onNavigate: (NavKey) -> Unit,
    modifier: Modifier = Modifier,
    settingsViewModel: SettingsViewModel = hiltViewModel(),
    themeViewModel: ThemeViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val isProEntitled by settingsViewModel.isProEntitled.collectAsStateWithLifecycle()
    val isIncomeHiddenByDefault by settingsViewModel.isIncomeHiddenByDefault.collectAsStateWithLifecycle(false)
    val themeUiState by themeViewModel.themeUiState.collectAsStateWithLifecycle()
    var showUpgradeSheet by remember { mutableStateOf(false) }
    var showSupportDialog by remember { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val isFdroidBuild = BuildConfig.IS_FDROID_BUILD

    fun open(section: SettingsSection) = onNavigate(SettingsPage(section))

    val bentoItems = listOf(
        BentoItem(
            id = "tracking",
            title = stringResource(R.string.settings_tracking_title),
            subtitle = stringResource(R.string.settings_tracking_summary),
            icon = Icons.Default.Sms,
            color = Color(0xFFF97316), // Vibrant Orange
            shape = androidx.compose.material3.MaterialShapes.Cookie9Sided,
            onClick = { open(SettingsSection.TRACKING) }
        ),
        BentoItem(
            id = "accounts",
            title = stringResource(R.string.settings_accounts_categories_title),
            subtitle = stringResource(R.string.settings_accounts_categories_summary),
            icon = Icons.Default.AccountBalance,
            color = Color(0xFFEF4444), // Coral Red
            shape = androidx.compose.material3.MaterialShapes.Sunny,
            onClick = { open(SettingsSection.ACCOUNTS) }
        ),
        BentoItem(
            id = "planning",
            title = stringResource(R.string.settings_planning_title),
            subtitle = stringResource(R.string.settings_planning_summary),
            icon = Icons.Default.AccountBalanceWallet,
            color = Color(0xFF10B981), // Emerald Green
            shape = androidx.compose.material3.MaterialShapes.Clover4Leaf,
            onClick = { open(SettingsSection.PLANNING) }
        ),
        BentoItem(
            id = "appearance",
            title = stringResource(R.string.settings_appearance_title),
            subtitle = stringResource(R.string.settings_appearance_subtitle),
            icon = Icons.Default.Palette,
            color = Color(0xFFA855F7), // Purple
            shape = androidx.compose.material3.MaterialShapes.Flower,
            onClick = { onNavigate(Appearance()) }
        ),
        BentoItem(
            id = "security",
            title = stringResource(R.string.settings_security_section),
            subtitle = stringResource(R.string.settings_security_summary),
            icon = Icons.Default.Lock,
            color = Color(0xFFEC4899), // Rose Pink
            shape = androidx.compose.material3.MaterialShapes.Cookie6Sided,
            onClick = { open(SettingsSection.SECURITY) }
        ),
        BentoItem(
            id = "data",
            title = stringResource(R.string.settings_data_section),
            subtitle = stringResource(R.string.settings_data_summary),
            icon = Icons.Default.Backup,
            color = Color(0xFF6366F1), // Indigo
            shape = androidx.compose.material3.MaterialShapes.Pentagon,
            onClick = { open(SettingsSection.DATA) }
        ),
        BentoItem(
            id = "ai",
            title = stringResource(R.string.settings_ai_section),
            subtitle = stringResource(R.string.settings_ai_summary),
            icon = Icons.Default.AutoAwesome,
            color = Color(0xFFEAB308), // Gold/Amber
            shape = androidx.compose.material3.MaterialShapes.Sunny,
            onClick = { open(SettingsSection.AI) }
        ),
        BentoItem(
            id = "notifications",
            title = stringResource(R.string.settings_notifications_section),
            subtitle = stringResource(R.string.settings_notifications_summary),
            icon = Icons.Default.Notifications,
            color = Color(0xFF0EA5E9), // Sky Blue
            shape = androidx.compose.material3.MaterialShapes.Cookie9Sided,
            onClick = { open(SettingsSection.NOTIFICATIONS) }
        ),
        BentoItem(
            id = "developer",
            title = stringResource(R.string.settings_developer_section),
            subtitle = stringResource(R.string.settings_developer_summary),
            icon = Icons.Default.Code,
            color = Color(0xFF64748B), // Slate Grey
            shape = androidx.compose.material3.MaterialShapes.Cookie9Sided,
            onClick = { open(SettingsSection.DEVELOPER) }
        ),
        BentoItem(
            id = "faq",
            title = stringResource(R.string.faq_title),
            subtitle = stringResource(R.string.settings_help_faq_subtitle),
            icon = Icons.AutoMirrored.Filled.Help,
            color = Color(0xFFF43F5E), // Crimson
            shape = androidx.compose.material3.MaterialShapes.Heart,
            onClick = { onNavigate(Faq) }
        )
    )

    SettingsPageScaffold(
        title = stringResource(R.string.settings_title),
        onNavigateBack = onNavigateBack,
        modifier = modifier
    ) {
        val isDark = isDarkTheme()
        val isDarkEffective = themeUiState.isDarkTheme ?: isDark
        val isAmoled = themeUiState.isAmoledMode && isDarkEffective
        val themeLabel = when {
            isAmoled -> stringResource(R.string.settings_quick_amoled)
            isDarkEffective -> stringResource(R.string.settings_theme_dark)
            else -> stringResource(R.string.settings_theme_light)
        }
        val themeIcon = when {
            isAmoled -> Icons.Default.Contrast
            isDarkEffective -> Icons.Default.DarkMode
            else -> Icons.Default.LightMode
        }

        // ── Settings Search Bar ──
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = {
                Text(
                    text = stringResource(R.string.settings_search_placeholder),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(
                            imageVector = Icons.Default.Clear,
                            contentDescription = stringResource(R.string.settings_search_clear),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(20.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f),
                unfocusedBorderColor = Color.Transparent
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = Spacing.xs)
        )

        val trimmedQuery = searchQuery.trim()
        if (trimmedQuery.isNotEmpty()) {
            val resolvedEntries = settingsSearchEntries.map { entry ->
                Triple(
                    entry,
                    stringResource(entry.titleRes),
                    stringResource(entry.sectionLabelRes)
                )
            }
            val queryLower = trimmedQuery.lowercase()
            val matches = resolvedEntries
                .mapNotNull { (entry, title, sectionLabel) ->
                    val titleLower = title.lowercase()
                    val sectionLower = sectionLabel.lowercase()
                    val keywordsLower = entry.keywords.lowercase()
                    val rank = when {
                        titleLower.startsWith(queryLower) -> 0
                        titleLower.contains(queryLower) -> 1
                        keywordsLower.split(' ').any { it.startsWith(queryLower) } -> 2
                        sectionLower.contains(queryLower) || keywordsLower.contains(queryLower) -> 3
                        else -> null
                    }
                    rank?.let { Triple(it, Triple(entry, title, sectionLabel), titleLower) }
                }
                .sortedWith(compareBy({ it.first }, { it.third }))
                .map { it.second }

            if (matches.isEmpty()) {
                SettingsGroup {
                    GroupedRow(position = ListItemPosition.Single) {
                        IconTile(
                            icon = Icons.Default.SearchOff,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        RowLabels(
                            title = stringResource(R.string.settings_search_no_results),
                            subtitle = trimmedQuery
                        )
                    }
                }
            } else {
                SettingsGroup {
                    matches.forEachIndexed { index, (entry, title, sectionLabel) ->
                        val (bg, fg) = tonal(entry.color, isDarkEffective)
                        val position = when {
                            matches.size == 1 -> ListItemPosition.Single
                            index == 0 -> ListItemPosition.Top
                            index == matches.lastIndex -> ListItemPosition.Bottom
                            else -> ListItemPosition.Middle
                        }
                        SettingsNavItem(
                            icon = entry.icon,
                            iconBgColor = bg,
                            iconTint = fg,
                            title = title,
                            subtitle = sectionLabel,
                            position = position,
                            onClick = {
                                when (val target = entry.target) {
                                    is SearchTarget.Section -> {
                                        val highlight = if (target.highlightByTitle) {
                                            "$HIGHLIGHT_TITLE_PREFIX$title"
                                        } else null
                                        onNavigate(SettingsPage(target.section, highlightSetting = highlight))
                                    }
                                    is SearchTarget.Screen -> onNavigate(target.key)
                                }
                            }
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(Spacing.md))
        } else {

        // ── Quick Toggles Bar ──
        SectionHeaderV2(
            title = stringResource(R.string.settings_quick_toggles),
            topSpacing = Spacing.xs
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .reveal(1),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            QuickToggleTile(
                label = themeLabel,
                icon = themeIcon,
                active = isDarkEffective,
                modifier = Modifier.weight(1f),
                onClick = {
                    when {
                        !isDarkEffective -> {
                            themeViewModel.updateDarkTheme(true)
                            themeViewModel.updateAmoledMode(false)
                        }
                        !isAmoled -> {
                            themeViewModel.updateDarkTheme(true)
                            themeViewModel.updateAmoledMode(true)
                        }
                        else -> {
                            themeViewModel.updateDarkTheme(false)
                            themeViewModel.updateAmoledMode(false)
                        }
                    }
                },
                onLongClick = { onNavigate(Appearance()) }
            )
            val activity = context as? androidx.fragment.app.FragmentActivity
            QuickToggleTile(
                label = "Lock Data",
                icon = if (isIncomeHiddenByDefault) Icons.Default.Lock else Icons.Default.LockOpen,
                active = isIncomeHiddenByDefault,
                modifier = Modifier.weight(1f),
                onClick = {
                    if (!isIncomeHiddenByDefault) {
                        settingsViewModel.updateIsIncomeHiddenByDefault(true)
                        AmountPrivacy.lockAll()
                    } else {
                        activity?.let { act ->
                            settingsViewModel.disableIncomeLockWithAuth(act)
                        } ?: settingsViewModel.updateIsIncomeHiddenByDefault(false)
                    }
                },
                onLongClick = {
                    onNavigate(SettingsPage(SettingsSection.SECURITY, highlightSetting = "income_lock"))
                }
            )
        }

        // ── Who Made This Hero Card ──
        SettingsGroup {
            SettingsNavItem(
                icon = Icons.Default.Explore,
                iconBgColor = Color(0xFFFEF08A),
                iconTint = Color(0xFFCA8A04),
                title = stringResource(R.string.about_journey_title),
                subtitle = stringResource(R.string.about_journey_subtitle),
                onClick = { onNavigate(AppJourney) },
                position = ListItemPosition.Single
            )
        }

        // ── All Settings Sections ──
        SectionHeaderV2(
            title = stringResource(R.string.settings_bento_all_sections),
            topSpacing = Spacing.sm
        )

        bentoItems.chunked(2).forEachIndexed { rowIndex, pair ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(148.dp)
                    .reveal(rowIndex + 2),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                pair.forEach { item ->
                    BentoCard(
                        title = item.title,
                        subtitle = item.subtitle,
                        icon = item.icon,
                        color = item.color,
                        shape = item.shape,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        isDark = isDarkEffective,
                        onClick = item.onClick
                    )
                }
                if (pair.size == 1) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }

        // ── About PennyWise Full-Width Bottom Card ──
        Spacer(modifier = Modifier.height(Spacing.xs))
        BentoCard(
            title = stringResource(R.string.settings_about_title),
            subtitle = stringResource(R.string.settings_about_subtitle),
            icon = Icons.Default.Info,
            color = Color(0xFF6366F1), // Indigo
            shape = androidx.compose.material3.MaterialShapes.Cookie12Sided,
            modifier = Modifier
                .fillMaxWidth()
                .height(116.dp)
                .reveal(bentoItems.size / 2 + 2),
            isDark = isDarkEffective,
            onClick = { onNavigate(About) }
        )
        Spacer(modifier = Modifier.height(Spacing.md))
        }
    }

    if (showUpgradeSheet) {
        UpgradeSheet(onDismiss = { showUpgradeSheet = false })
    }

    if (showSupportDialog) {
        SupportDevelopmentDialog(onDismiss = { showSupportDialog = false })
    }
}

/**
 * Bento Grid colorful rounded card with rotating watermark shape.
 */
@Composable
private fun BentoCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    color: Color,
    shape: RoundedPolygon,
    modifier: Modifier = Modifier,
    badge: String? = null,
    isDark: Boolean = isDarkTheme(),
    onClick: () -> Unit
) {
    val (bg, fg) = tonal(color, isDark)
    Box(
        modifier = modifier
            .springClick(shape = RoundedCornerShape(28.dp), onClick = onClick)
            .background(bg, RoundedCornerShape(28.dp))
            .clip(RoundedCornerShape(28.dp))
            .padding(Spacing.md)
    ) {
        // Rotating background watermark
        TurningShape(
            shape = shape,
            color = fg.copy(alpha = 0.10f),
            size = 110.dp,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .offset(28.dp, 28.dp),
            periodMs = 36_000
        )

        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .background(fg.copy(alpha = 0.16f), shape.toShape()),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(22.dp))
                }
                if (badge != null) {
                    Surface(
                        shape = CircleShape,
                        color = fg,
                        contentColor = bg
                    ) {
                        Text(
                            text = badge,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(Spacing.xs))

            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = fg.copy(alpha = 0.85f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * Compact Quick Toggle tile with bouncy spring feedback.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QuickToggleTile(
    label: String,
    icon: ImageVector,
    active: Boolean,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val bg = if (active) cs.primaryContainer else cs.surfaceContainerHigh
    val fg = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant
    val clickModifier = if (onLongClick != null) {
        Modifier
            .clip(RoundedCornerShape(20.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    } else {
        Modifier.springClick(shape = RoundedCornerShape(20.dp), onClick = onClick)
    }
    Row(
        modifier = modifier
            .height(60.dp)
            .then(clickModifier)
            .background(bg, RoundedCornerShape(20.dp))
            .padding(horizontal = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(20.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** The frame shared by the hub and its pages; [intro] says what a page is for. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsPageScaffold(
    title: String,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    intro: String? = null,
    heroIcon: ImageVector? = null,
    heroColor: Color? = null,
    heroShape: RoundedPolygon? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val hazeState = remember { HazeState() }
    val isDark = isDarkTheme()

    PennyWiseScaffold(
        modifier = modifier,
        containerColor = Color.Transparent,
        customTopBar = {
            CustomTitleTopAppBar(
                scrollBehaviorSmall = scrollBehavior,
                scrollBehaviorLarge = scrollBehavior,
                title = "",
                hasBackButton = true,
                navigationContent = { SettingsNavigationContent(onNavigateBack) },
                hazeState = hazeState
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(hazeState)
                .background(MaterialTheme.colorScheme.background)
                .overScrollVertical()
                .verticalScroll(rememberScrollState())
                .padding(paddingValues)
                .padding(Dimensions.Padding.content),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            if (title.isNotEmpty()) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = Spacing.xs)
                )
            }
            if (intro != null) {
                Text(
                    text = intro,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Normal,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.xs, vertical = Spacing.xs)
                )
                Spacer(modifier = Modifier.height(Spacing.xs))
            }
            content()
        }
    }
}

@Composable
internal fun SettingsGroup(
    content: @Composable ColumnScope.() -> Unit
) {
    GroupedList(content = content)
}

@Composable
internal fun SettingsNavItem(
    icon: ImageVector,
    iconBgColor: Color,
    iconTint: Color,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    position: ListItemPosition,
    trailingText: String? = null,
    trailingIcon: ImageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight
) {
    val highlightedTitle = LocalHighlightedSettingTitle.current
    val isSearchHighlighted = highlightedTitle != null && highlightedTitle == title
    val rowContent: @Composable () -> Unit = {
        GroupedRow(position = position, onClick = onClick) {
            IconTile(icon = icon, containerColor = iconBgColor, contentColor = iconTint)
            RowLabels(title = title, subtitle = subtitle)
            if (trailingText != null) {
                Text(
                    text = trailingText,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                    modifier = Modifier.widthIn(max = Dimensions.Component.rowValueMaxWidth)
                )
            }
            Icon(
                imageVector = trailingIcon,
                contentDescription = null,
                modifier = Modifier.size(Dimensions.Icon.inline),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
    if (isSearchHighlighted) {
        var showHighlight by remember(title) { mutableStateOf(true) }
        val requester = remember { BringIntoViewRequester() }
        LaunchedEffect(title) {
            showHighlight = true
            requester.bringIntoView()
            delay(3000)
            showHighlight = false
        }
        HighlightableSettingRow(isHighlighted = showHighlight, bringIntoViewRequester = requester) {
            rowContent()
        }
    } else {
        rowContent()
    }
}

@Composable
internal fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    iconBgColor: Color,
    iconTint: Color,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    position: ListItemPosition,
    enabled: Boolean = true,
    modifier: Modifier = Modifier
) {
    val highlightedTitle = LocalHighlightedSettingTitle.current
    val isSearchHighlighted = highlightedTitle != null && highlightedTitle == title
    val rowContent: @Composable () -> Unit = {
        GroupedRow(
            position = position,
            enabled = enabled,
            modifier = modifier,
            onClick = { onCheckedChange(!checked) }
        ) {
            IconTile(icon = icon, containerColor = iconBgColor, contentColor = iconTint)
            RowLabels(
                title = title,
                subtitle = subtitle,
                subtitleColor = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.error
            )
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = enabled
            )
        }
    }
    if (isSearchHighlighted) {
        var showHighlight by remember(title) { mutableStateOf(true) }
        val requester = remember { BringIntoViewRequester() }
        LaunchedEffect(title) {
            showHighlight = true
            requester.bringIntoView()
            delay(3000)
            showHighlight = false
        }
        HighlightableSettingRow(isHighlighted = showHighlight, bringIntoViewRequester = requester) {
            rowContent()
        }
    } else {
        rowContent()
    }
}

internal class SettingsChoice(
    val label: String,
    val selected: Boolean,
    val description: String? = null,
    val onSelect: () -> Unit
)

/**
 * Pick one of [choices]: picking applies it and closes the sheet.
 * A choice that opens another surface should do so from [onDismiss], once the sheet is gone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsChoiceSheet(
    title: String,
    choices: List<SettingsChoice>,
    onDismiss: () -> Unit,
    body: String? = null
) {
    val sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    val scope = rememberCoroutineScope()
    // Long lists (31 days, every currency) open on the current choice.
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = (choices.indexOfFirst { it.selected } - 2).coerceAtLeast(0)
    )

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier.padding(horizontal = Dimensions.Padding.content),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (body != null) {
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(modifier = Modifier.height(Spacing.sm))
        LazyColumn(
            state = listState,
            modifier = Modifier
                .selectableGroup()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(bottom = Spacing.md)
        ) {
            items(choices) { choice ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = choice.selected,
                            role = Role.RadioButton,
                            onClick = {
                                choice.onSelect()
                                scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
                            }
                        )
                        .defaultMinSize(minHeight = Dimensions.Component.minTouchTarget)
                        .padding(horizontal = Dimensions.Padding.content, vertical = Spacing.sm),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.md),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = choice.selected, onClick = null)
                    Column {
                        Text(choice.label, style = MaterialTheme.typography.bodyLarge)
                        if (choice.description != null) {
                            Text(
                                text = choice.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsNavigationContent(onNavigateBack: () -> Unit) {
    IconButton(onClick = onNavigateBack) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = stringResource(R.string.appearance_back),
            tint = MaterialTheme.colorScheme.onSurface
        )
    }
}
