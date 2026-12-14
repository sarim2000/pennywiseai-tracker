package com.pennywiseai.tracker.presentation.settings

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import com.pennywiseai.tracker.ui.theme.isDarkTheme
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material.icons.filled.Sell
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Tonality
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import com.pennywiseai.tracker.presentation.common.TimePeriod
import com.pennywiseai.tracker.presentation.common.TransactionTypeFilter
import com.pennywiseai.tracker.presentation.analytics.AnalyticsGroupBy
import com.pennywiseai.tracker.presentation.analytics.TrendGranularity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import com.pennywiseai.tracker.R
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.data.preferences.AccentColor
import com.pennywiseai.tracker.data.preferences.AppFont
import com.pennywiseai.tracker.data.preferences.CoverStyle
import com.pennywiseai.tracker.data.preferences.NavBarStyle
import com.pennywiseai.tracker.data.preferences.ThemeStyle
import com.pennywiseai.tracker.data.preferences.UiDensity
import com.pennywiseai.tracker.presentation.navigation.BottomNavItem
import com.pennywiseai.tracker.ui.components.ConnectedChoiceRow
import com.pennywiseai.tracker.ui.components.CustomTitleTopAppBar
import com.pennywiseai.tracker.ui.components.PennyWiseScaffold
import com.pennywiseai.tracker.ui.components.PreferenceSwitch
import com.pennywiseai.tracker.ui.components.cards.GroupedList
import com.pennywiseai.tracker.ui.components.cards.HighlightableSettingRow
import com.pennywiseai.tracker.ui.components.cards.IconTile
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.SectionHeaderV2
import com.pennywiseai.tracker.ui.components.getCoverGradientColors
import com.pennywiseai.tracker.ui.effects.BlurredAnimatedVisibility
import com.pennywiseai.tracker.ui.effects.overScrollVertical
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Dawn_Foam
import com.pennywiseai.tracker.ui.theme.Dawn_Foam_secondary
import com.pennywiseai.tracker.ui.theme.Dawn_Foam_tertiary
import com.pennywiseai.tracker.ui.theme.Dawn_Gold
import com.pennywiseai.tracker.ui.theme.Dawn_Gold_secondary
import com.pennywiseai.tracker.ui.theme.Dawn_Gold_tertiary
import com.pennywiseai.tracker.ui.theme.Dawn_Highlight
import com.pennywiseai.tracker.ui.theme.Dawn_Highlight_secondary
import com.pennywiseai.tracker.ui.theme.Dawn_Highlight_tertiary
import com.pennywiseai.tracker.ui.theme.Dawn_Iris
import com.pennywiseai.tracker.ui.theme.Dawn_Iris_secondary
import com.pennywiseai.tracker.ui.theme.Dawn_Iris_tertiary
import com.pennywiseai.tracker.ui.theme.Dawn_Love
import com.pennywiseai.tracker.ui.theme.Dawn_Love_secondary
import com.pennywiseai.tracker.ui.theme.Dawn_Love_tertiary
import com.pennywiseai.tracker.ui.theme.Dawn_Muted
import com.pennywiseai.tracker.ui.theme.Dawn_Muted_secondary
import com.pennywiseai.tracker.ui.theme.Dawn_Muted_tertiary
import com.pennywiseai.tracker.ui.theme.Dawn_Overlay
import com.pennywiseai.tracker.ui.theme.Dawn_Overlay_secondary
import com.pennywiseai.tracker.ui.theme.Dawn_Overlay_tertiary
import com.pennywiseai.tracker.ui.theme.Dawn_Pine
import com.pennywiseai.tracker.ui.theme.Dawn_Pine_secondary
import com.pennywiseai.tracker.ui.theme.Dawn_Pine_tertiary
import com.pennywiseai.tracker.ui.theme.Dawn_Rose
import com.pennywiseai.tracker.ui.theme.Dawn_Rose_secondary
import com.pennywiseai.tracker.ui.theme.Dawn_Rose_tertiary
import com.pennywiseai.tracker.ui.theme.Dawn_Subtle
import com.pennywiseai.tracker.ui.theme.Dawn_Subtle_secondary
import com.pennywiseai.tracker.ui.theme.Dawn_Subtle_tertiary
import com.pennywiseai.tracker.ui.theme.Dawn_Surface
import com.pennywiseai.tracker.ui.theme.Dawn_Surface_secondary
import com.pennywiseai.tracker.ui.theme.Dawn_Surface_tertiary
import com.pennywiseai.tracker.ui.theme.Dawn_Text
import com.pennywiseai.tracker.ui.theme.Dawn_Text_secondary
import com.pennywiseai.tracker.ui.theme.Dawn_Text_tertiary
import com.pennywiseai.tracker.ui.theme.RosePine_Foam
import com.pennywiseai.tracker.ui.theme.RosePine_Foam_secondary
import com.pennywiseai.tracker.ui.theme.RosePine_Foam_tertiary
import com.pennywiseai.tracker.ui.theme.RosePine_Gold
import com.pennywiseai.tracker.ui.theme.RosePine_Gold_secondary
import com.pennywiseai.tracker.ui.theme.RosePine_Gold_tertiary
import com.pennywiseai.tracker.ui.theme.RosePine_Highlight
import com.pennywiseai.tracker.ui.theme.RosePine_Highlight_secondary
import com.pennywiseai.tracker.ui.theme.RosePine_Highlight_tertiary
import com.pennywiseai.tracker.ui.theme.RosePine_Iris
import com.pennywiseai.tracker.ui.theme.RosePine_Iris_secondary
import com.pennywiseai.tracker.ui.theme.RosePine_Iris_tertiary
import com.pennywiseai.tracker.ui.theme.RosePine_Love
import com.pennywiseai.tracker.ui.theme.RosePine_Love_secondary
import com.pennywiseai.tracker.ui.theme.RosePine_Love_tertiary
import com.pennywiseai.tracker.ui.theme.RosePine_Muted
import com.pennywiseai.tracker.ui.theme.RosePine_Muted_secondary
import com.pennywiseai.tracker.ui.theme.RosePine_Muted_tertiary
import com.pennywiseai.tracker.ui.theme.RosePine_Overlay
import com.pennywiseai.tracker.ui.theme.RosePine_Overlay_secondary
import com.pennywiseai.tracker.ui.theme.RosePine_Overlay_tertiary
import com.pennywiseai.tracker.ui.theme.RosePine_Pine
import com.pennywiseai.tracker.ui.theme.RosePine_Pine_secondary
import com.pennywiseai.tracker.ui.theme.RosePine_Pine_tertiary
import com.pennywiseai.tracker.ui.theme.RosePine_Rose
import com.pennywiseai.tracker.ui.theme.RosePine_Rose_secondary
import com.pennywiseai.tracker.ui.theme.RosePine_Rose_tertiary
import com.pennywiseai.tracker.ui.theme.RosePine_Subtle
import com.pennywiseai.tracker.ui.theme.RosePine_Subtle_secondary
import com.pennywiseai.tracker.ui.theme.RosePine_Subtle_tertiary
import com.pennywiseai.tracker.ui.theme.RosePine_Surface
import com.pennywiseai.tracker.ui.theme.RosePine_Surface_secondary
import com.pennywiseai.tracker.ui.theme.RosePine_Surface_tertiary
import com.pennywiseai.tracker.ui.theme.RosePine_Text
import com.pennywiseai.tracker.ui.theme.RosePine_Text_secondary
import com.pennywiseai.tracker.ui.theme.RosePine_Text_tertiary
import com.pennywiseai.tracker.ui.theme.GoogleSansFlexHeadingFamily
import com.pennywiseai.tracker.ui.theme.SNProFontFamily
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.viewmodel.ThemeViewModel
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppearanceScreen(
    onNavigateBack: () -> Unit,
    highlightSetting: String? = null,
    modifier: Modifier = Modifier,
    themeViewModel: ThemeViewModel = hiltViewModel()
) {
    val themeUiState by themeViewModel.themeUiState.collectAsStateWithLifecycle()

    var activeHighlightSetting by remember { mutableStateOf(highlightSetting) }
    var showChatCautionDialog by remember { mutableStateOf(false) }
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val hazeState = remember { HazeState() }

    PennyWiseScaffold(
        modifier = modifier,
        containerColor = Color.Transparent,
        customTopBar = {
            CustomTitleTopAppBar(
                title = "",
                scrollBehaviorSmall = scrollBehavior,
                scrollBehaviorLarge = scrollBehavior,
                hazeState = hazeState,
                hasBackButton = true,
                navigationContent = { SettingsNavigationContent(onNavigateBack) }
            )
        }
    ) { paddingValues ->
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(state = hazeState)
                    .overScrollVertical()
                    .verticalScroll(rememberScrollState())
                    .padding(paddingValues)
                    .padding(top = Dimensions.Padding.content),
                verticalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                Text(
                    text = stringResource(R.string.appearance_title),
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Dimensions.Padding.content)
                        .padding(bottom = Spacing.xs)
                )

                Text(
                    text = stringResource(R.string.settings_appearance_subtitle),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Normal,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Dimensions.Padding.content)
                        .padding(bottom = Spacing.xs)
                )

                // Theme section: Mode + Style + Accent + AMOLED/Blur toggles
                Column(
                    modifier = Modifier.animateContentSize(),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    // Theme Mode Selector (System / Light / Dark)
                    ThemeModeSelector(
                        currentMode = themeUiState.isDarkTheme,
                        onModeSelected = { themeViewModel.updateDarkTheme(it) }
                    )

                    // Theme Style Selector (Dynamic / Branded)
                    ThemeStyleSelector(
                        currentStyle = themeUiState.themeStyle,
                        onStyleSelected = { themeViewModel.updateThemeStyle(it) }
                    )

                    // Accent Color Picker with ColorSchemeBox (only when branded)
                    BlurredAnimatedVisibility(
                        visible = themeUiState.themeStyle == ThemeStyle.BRANDED,
                        enter = fadeIn() + slideInVertically { -it },
                        exit = fadeOut() + slideOutVertically { -it },
                        modifier = Modifier.animateContentSize().zIndex(-1f)
                    ) {
                        val isDark = themeUiState.isDarkTheme ?: isDarkTheme()

                        LazyRow(
                            contentPadding = PaddingValues(Spacing.md),
                            horizontalArrangement = Arrangement.spacedBy(Spacing.md)
                        ) {
                            items(AccentColor.entries) { accent ->
                                val color = getAccentColorForDisplay(accent, isDark)
                                val secondary = getSecondaryColorForDisplay(accent, isDark)
                                val tertiary = getTertiaryColorForDisplay(accent, isDark)
                                val isSelected = themeUiState.accentColor == accent

                                ColorSchemeBox(
                                    accent = color,
                                    secondary = secondary,
                                    tertiary = tertiary,
                                    onClick = { themeViewModel.updateAccentColor(accent) },
                                    isSelected = isSelected
                                )
                            }
                        }
                    }

                    // AMOLED toggle (only relevant when dark theme is active)
                    val showAmoled = themeUiState.isDarkTheme != false
                    if (showAmoled) {
                        GroupedList {
                            PreferenceSwitch(
                                title = stringResource(R.string.appearance_amoled_title),
                                subtitle = stringResource(R.string.appearance_amoled_subtitle),
                                checked = themeUiState.isAmoledMode,
                                onCheckedChange = { themeViewModel.updateAmoledMode(it) },
                                leadingIcon = {
                                    IconTile(
                                        icon = Icons.Default.DarkMode,
                                        containerColor = if (themeUiState.isAmoledMode) {
                                            MaterialTheme.colorScheme.primaryContainer
                                        } else MaterialTheme.colorScheme.surfaceContainerHigh,
                                        contentColor = if (themeUiState.isAmoledMode) {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        } else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                },
                                position = ListItemPosition.Single
                            )
                        }
                    }
                }

                // Navigation Style Section
                SectionHeaderV2(
                    title = stringResource(R.string.appearance_navigation_section),
                    modifier = Modifier.padding(start = Dimensions.Padding.content)
                )
                NavBarStyleSelector(
                    currentStyle = themeUiState.navBarStyle,
                    onStyleSelected = { themeViewModel.updateNavBarStyle(it) }
                )

                // Bottom bar tabs (#912). Home always stays, so it isn't listed.
                SectionHeaderV2(
                    title = stringResource(R.string.appearance_bottom_bar_section),
                    subtitle = stringResource(R.string.appearance_bottom_bar_subtitle),
                    modifier = Modifier.padding(start = Dimensions.Padding.content)
                )
                val hideableTabs = BottomNavItem.hideable
                GroupedList {
                    hideableTabs.forEachIndexed { index, tab ->
                        val shown = tab.route !in themeUiState.hiddenNavTabs
                        PreferenceSwitch(
                            title = stringResource(tab.titleRes),
                            checked = shown,
                            onCheckedChange = { visible ->
                                if (visible && tab == BottomNavItem.Chat) {
                                    showChatCautionDialog = true
                                }
                                themeViewModel.setNavTabVisible(tab.route, visible)
                            },
                            leadingIcon = {
                                IconTile(
                                    icon = tab.icon,
                                    containerColor = if (shown) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else MaterialTheme.colorScheme.surfaceContainerHigh,
                                    contentColor = if (shown) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            },
                            position = ListItemPosition.from(index, hideableTabs.size)
                        )
                    }
                }

                if (showChatCautionDialog) {
                    AlertDialog(
                        onDismissRequest = { showChatCautionDialog = false },
                        icon = {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        },
                        title = {
                            Text(stringResource(R.string.chat_tab_caution_title))
                        },
                        text = {
                            Text(stringResource(R.string.chat_tab_caution_desc))
                        },
                        confirmButton = {
                            TextButton(
                                onClick = { showChatCautionDialog = false }
                            ) {
                                Text(stringResource(R.string.settings_action_ok))
                            }
                        }
                    )
                }

                // Cover Style Section
                SectionHeaderV2(
                    title = stringResource(R.string.appearance_cover_section),
                    modifier = Modifier.padding(start = Dimensions.Padding.content)
                )
                CoverStyleSelector(
                    currentStyle = themeUiState.coverStyle,
                    isDark = themeUiState.isDarkTheme ?: isDarkTheme(),
                    onStyleSelected = { themeViewModel.updateCoverStyle(it) }
                )

                // UI Density Section
                SectionHeaderV2(
                    title = stringResource(R.string.appearance_density_section),
                    subtitle = stringResource(R.string.appearance_density_subtitle),
                    modifier = Modifier.padding(start = Dimensions.Padding.content)
                )
                ConnectedChoiceRow(
                    options = listOf(UiDensity.COMPACT, UiDensity.RELAXED),
                    selected = themeUiState.uiDensity,
                    onSelect = { themeViewModel.updateUiDensity(it) },
                    label = { density ->
                        when (density) {
                            UiDensity.COMPACT -> stringResource(R.string.appearance_density_compact)
                            UiDensity.RELAXED -> stringResource(R.string.appearance_density_relaxed)
                        }
                    },
                    modifier = Modifier.padding(horizontal = Spacing.md)
                )

                // Font Selection Section
                SectionHeaderV2(
                    title = stringResource(R.string.appearance_fonts_section),
                    modifier = Modifier.padding(start = Dimensions.Padding.content)
                )
                FontSelector(
                    currentFont = themeUiState.appFont,
                    onFontSelected = { themeViewModel.updateAppFont(it) }
                )

                // Motion & Polish Section
                SectionHeaderV2(
                    title = stringResource(R.string.appearance_motion_section),
                    modifier = Modifier.padding(start = Dimensions.Padding.content)
                )
                GroupedList {
                    PreferenceSwitch(
                        title = stringResource(R.string.appearance_motion_odometer_title),
                        subtitle = stringResource(R.string.appearance_motion_odometer_subtitle),
                        checked = themeUiState.odometerAnimationsEnabled,
                        onCheckedChange = { themeViewModel.updateOdometerAnimationsEnabled(it) },
                        leadingIcon = {
                            IconTile(
                                icon = Icons.Default.Speed,
                                containerColor = if (themeUiState.odometerAnimationsEnabled) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentColor = if (themeUiState.odometerAnimationsEnabled) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        },
                        position = ListItemPosition.Top
                    )
                    PreferenceSwitch(
                        title = stringResource(R.string.appearance_motion_reveal_title),
                        subtitle = stringResource(R.string.appearance_motion_reveal_subtitle),
                        checked = themeUiState.circularThemeRevealEnabled,
                        onCheckedChange = { themeViewModel.updateCircularThemeRevealEnabled(it) },
                        leadingIcon = {
                            IconTile(
                                icon = Icons.Default.Tonality,
                                containerColor = if (themeUiState.circularThemeRevealEnabled) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentColor = if (themeUiState.circularThemeRevealEnabled) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        },
                        position = ListItemPosition.Bottom
                    )
                }

                Spacer(modifier = Modifier.height(Spacing.xl))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DefaultMultiSelectSheet(
    title: String,
    subtitle: String,
    items: List<Pair<String, String>>, // key to display label
    selectedKeys: Set<String>,
    onSelectionChanged: (Set<String>) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    var currentSelection by remember(selectedKeys) { mutableStateOf(selectedKeys) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .padding(horizontal = Dimensions.Padding.content)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(Spacing.xs))
            LazyColumn(
                modifier = Modifier.selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                item {
                    val isAll = currentSelection.isEmpty()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                currentSelection = emptySet()
                                onSelectionChanged(emptySet())
                            }
                            .defaultMinSize(minHeight = Dimensions.Component.minTouchTarget)
                            .padding(vertical = Spacing.xs),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = isAll,
                            onCheckedChange = null
                        )
                        Text(
                            text = stringResource(R.string.filter_type_all),
                            style = MaterialTheme.typography.bodyLarge
                        )
                    }
                }
                items(items) { (key, label) ->
                    val isChecked = key in currentSelection
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                val next = if (isChecked) {
                                    currentSelection - key
                                } else {
                                    currentSelection + key
                                }
                                currentSelection = next
                                onSelectionChanged(next)
                            }
                            .defaultMinSize(minHeight = Dimensions.Component.minTouchTarget)
                            .padding(vertical = Spacing.xs),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = isChecked,
                            onCheckedChange = null
                        )
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyLarge
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(Spacing.sm))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DefaultTransactionTypesSheet(
    selectedTypes: Set<String>,
    onTypesSelected: (Set<String>) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    val scope = rememberCoroutineScope()
    var currentTypes by remember(selectedTypes) { mutableStateOf(selectedTypes) }
    val availableTypes = listOf(
        TransactionTypeFilter.EXPENSE,
        TransactionTypeFilter.INCOME,
        TransactionTypeFilter.INVESTMENT,
        TransactionTypeFilter.CREDIT,
        TransactionTypeFilter.SPENDING,
        TransactionTypeFilter.TRANSFER
    )

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .padding(horizontal = Dimensions.Padding.content)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Text(
                stringResource(R.string.appearance_default_types_title),
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                stringResource(R.string.appearance_default_types_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(Spacing.xs))
            LazyColumn(
                modifier = Modifier.selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                items(availableTypes) { type ->
                    val isChecked = type.name in currentTypes
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                val next = if (isChecked) {
                                    val filtered = currentTypes - type.name
                                    if (filtered.isEmpty()) setOf(TransactionTypeFilter.EXPENSE.name) else filtered
                                } else {
                                    currentTypes + type.name
                                }
                                currentTypes = next
                                onTypesSelected(next)
                            }
                            .defaultMinSize(minHeight = Dimensions.Component.minTouchTarget)
                            .padding(vertical = Spacing.xs),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = isChecked,
                            onCheckedChange = null
                        )
                        Text(
                            text = stringResource(type.labelRes),
                            style = MaterialTheme.typography.bodyLarge
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(Spacing.sm))
        }
    }
}

// --- Navigation back button ---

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

// --- Theme Mode Selector (System / Light / Dark) ---

@Composable
private fun ThemeModeSelector(
    currentMode: Boolean?,
    onModeSelected: (Boolean?) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.md),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        data class ModeOption(
            val label: String,
            val icon: androidx.compose.ui.graphics.vector.ImageVector,
            val value: Boolean?,
            val topStart: Int, val topEnd: Int,
            val bottomStart: Int, val bottomEnd: Int
        )

        val options = listOf(
            ModeOption(stringResource(R.string.appearance_mode_system), Icons.Default.AutoAwesome, null, 16, 4, 16, 4),
            ModeOption(stringResource(R.string.appearance_mode_light), Icons.Default.LightMode, false, 4, 4, 4, 4),
            ModeOption(stringResource(R.string.appearance_mode_dark), Icons.Default.DarkMode, true, 4, 16, 4, 16)
        )

        options.forEachIndexed { index, option ->
            val isSelected = currentMode == option.value
            val shape = RoundedCornerShape(
                topStart = option.topStart.dp,
                topEnd = option.topEnd.dp,
                bottomStart = option.bottomStart.dp,
                bottomEnd = option.bottomEnd.dp
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(shape)
                    .background(
                        color = if (isSelected) MaterialTheme.colorScheme.secondary
                        else MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = shape
                    )
                    .padding(horizontal = Spacing.xs, vertical = Spacing.md)
                    .clickable(
                        onClick = { onModeSelected(option.value) },
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        option.icon,
                        contentDescription = null,
                        tint = if (isSelected) MaterialTheme.colorScheme.onSecondary
                        else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(Dimensions.Icon.medium)
                    )
                    Text(
                        text = option.label,
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                        color = if (isSelected) MaterialTheme.colorScheme.onSecondary
                        else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            if (index < options.lastIndex) {
                Spacer(modifier = Modifier.width(2.dp))
            }
        }
    }
}

// --- Theme Style Selector (Dynamic / Branded) ---

@Composable
private fun ThemeStyleSelector(
    currentStyle: ThemeStyle,
    onStyleSelected: (ThemeStyle) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.md),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            // Dynamic Option (only on Android 12+)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(80.dp)
                        .clip(RoundedCornerShape(Dimensions.CornerRadius.large))
                        .background(
                            color = if (currentStyle == ThemeStyle.DYNAMIC)
                                MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceContainerLow
                        )
                        .clickable { onStyleSelected(ThemeStyle.DYNAMIC) },
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = stringResource(R.string.appearance_style_dynamic),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (currentStyle == ThemeStyle.DYNAMIC)
                                MaterialTheme.colorScheme.onPrimaryContainer
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = stringResource(R.string.appearance_style_dynamic_subtitle),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (currentStyle == ThemeStyle.DYNAMIC)
                                MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Default/Branded Option
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(80.dp)
                    .clip(RoundedCornerShape(Dimensions.CornerRadius.large))
                    .background(
                        color = if (currentStyle == ThemeStyle.BRANDED)
                            MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerLow
                    )
                    .clickable { onStyleSelected(ThemeStyle.BRANDED) },
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = stringResource(R.string.appearance_style_default),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (currentStyle == ThemeStyle.BRANDED)
                            MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = stringResource(R.string.appearance_style_default_subtitle),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (currentStyle == ThemeStyle.BRANDED)
                            MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

// --- ColorSchemeBox ---

@Composable
private fun ColorSchemeBox(
    accent: Color,
    secondary: Color,
    tertiary: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    isSelected: Boolean = false
) {
    Box(
        modifier = modifier
            .size(110.dp)
            .clip(RoundedCornerShape(Spacing.md))
            .then(
                if (isSelected) {
                    Modifier.border(
                        width = 2.dp,
                        color = accent.copy(0.7f),
                        shape = RoundedCornerShape(Spacing.md)
                    )
                } else Modifier
            )
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .clickable(
                onClick = onClick,
                indication = null,
                interactionSource = remember { MutableInteractionSource() }
            )
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            Text(
                text = "Abc",
                style = MaterialTheme.typography.labelMedium,
                color = accent,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            Column {
                Box(
                    modifier = Modifier
                        .height(16.dp)
                        .width(27.dp)
                        .background(
                            color = tertiary,
                            shape = RoundedCornerShape(Spacing.sm)
                        )
                )
                Spacer(modifier = Modifier.height(Spacing.xs))
                Box(
                    modifier = Modifier
                        .height(16.dp)
                        .width(47.dp)
                        .background(
                            color = secondary,
                            shape = RoundedCornerShape(Spacing.sm)
                        )
                )
            }

            Box(
                modifier = Modifier
                    .align(Alignment.End)
                    .size(20.dp)
                    .background(
                        accent,
                        RoundedCornerShape(Spacing.xs)
                    )
            )
        }
    }
}

// --- Navigation Bar Style Selector ---

@Composable
private fun NavBarStyleSelector(
    currentStyle: NavBarStyle,
    onStyleSelected: (NavBarStyle) -> Unit
) {
    Column(
        modifier = Modifier.animateContentSize().fillMaxWidth().padding(horizontal = Spacing.md),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            // Normal Option (Default, on the left)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(80.dp)
                    .clip(
                        RoundedCornerShape(
                            topStart = 16.dp, topEnd = 4.dp,
                            bottomStart = 16.dp, bottomEnd = 4.dp
                        )
                    )
                    .background(
                        color = if (currentStyle == NavBarStyle.NORMAL)
                            MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerLow
                    )
                    .clickable { onStyleSelected(NavBarStyle.NORMAL) },
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = stringResource(R.string.appearance_nav_normal),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (currentStyle == NavBarStyle.NORMAL)
                            MaterialTheme.colorScheme.onSecondaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = stringResource(R.string.appearance_nav_normal_subtitle),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (currentStyle == NavBarStyle.NORMAL)
                            MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.7f)
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Floating Option (on the right)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(80.dp)
                    .clip(
                        RoundedCornerShape(
                            topStart = 4.dp, topEnd = 16.dp,
                            bottomStart = 4.dp, bottomEnd = 16.dp
                        )
                    )
                    .background(
                        color = if (currentStyle == NavBarStyle.FLOATING)
                            MaterialTheme.colorScheme.tertiaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerLow
                    )
                    .clickable { onStyleSelected(NavBarStyle.FLOATING) },
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = stringResource(R.string.appearance_nav_floating),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (currentStyle == NavBarStyle.FLOATING)
                            MaterialTheme.colorScheme.onTertiaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = stringResource(R.string.appearance_nav_floating_subtitle),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (currentStyle == NavBarStyle.FLOATING)
                            MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.7f)
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

// --- Cover Style Selector ---

@Composable
private fun CoverStyleSelector(
    currentStyle: CoverStyle,
    isDark: Boolean,
    onStyleSelected: (CoverStyle) -> Unit
) {
    LazyRow(
        modifier = Modifier.padding(horizontal = Spacing.md),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        contentPadding = PaddingValues(vertical = Spacing.xs)
    ) {
        items(CoverStyle.entries.toList()) { style ->
            val isSelected = currentStyle == style

            Box(
                modifier = Modifier
                    .size(width = 80.dp, height = 56.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .then(
                        if (style == CoverStyle.NONE) {
                            Modifier.background(MaterialTheme.colorScheme.surfaceContainerLow)
                        } else {
                            Modifier.background(
                                Brush.verticalGradient(
                                    colors = getCoverGradientColors(style, isDark, forPreview = true)
                                )
                            )
                        }
                    )
                    .then(
                        if (isSelected) Modifier.border(
                            width = 3.dp,
                            color = MaterialTheme.colorScheme.primary,
                            shape = RoundedCornerShape(12.dp)
                        ) else Modifier
                    )
                    .clickable { onStyleSelected(style) },
                contentAlignment = Alignment.Center
            ) {
                if (style == CoverStyle.NONE) {
                    Text(
                        text = stringResource(R.string.appearance_cover_none),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (isSelected) {
                    Icon(
                        Icons.Default.Check,
                        contentDescription = stringResource(R.string.appearance_cover_selected),
                        tint = Color.White,
                        modifier = Modifier.size(Dimensions.Icon.medium)
                    )
                }
            }
        }
    }
}

// --- Font Selector ---

@Composable
private fun FontSelector(
    currentFont: AppFont,
    onFontSelected: (AppFont) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.md),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            // System Default Option
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(80.dp)
                    .clip(
                        RoundedCornerShape(
                            topStart = 16.dp, topEnd = 4.dp,
                            bottomStart = 16.dp, bottomEnd = 4.dp
                        )
                    )
                    .background(
                        color = if (currentFont == AppFont.SYSTEM)
                            MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerLow
                    )
                    .clickable { onFontSelected(AppFont.SYSTEM) },
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = stringResource(R.string.appearance_font_default),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Default,
                        color = if (currentFont == AppFont.SYSTEM)
                            MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = stringResource(R.string.appearance_font_default_subtitle),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Default,
                        color = if (currentFont == AppFont.SYSTEM)
                            MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // SN Pro Option
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(80.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(
                        color = if (currentFont == AppFont.SN_PRO)
                            MaterialTheme.colorScheme.tertiaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerLow
                    )
                    .clickable { onFontSelected(AppFont.SN_PRO) },
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "SN Pro",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        fontFamily = SNProFontFamily,
                        color = if (currentFont == AppFont.SN_PRO)
                            MaterialTheme.colorScheme.onTertiaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = stringResource(R.string.appearance_font_sn_pro_subtitle),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = SNProFontFamily,
                        color = if (currentFont == AppFont.SN_PRO)
                            MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.7f)
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Google Sans Flex Option
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(80.dp)
                    .clip(
                        RoundedCornerShape(
                            topStart = 4.dp, topEnd = 16.dp,
                            bottomStart = 4.dp, bottomEnd = 16.dp
                        )
                    )
                    .background(
                        color = if (currentFont == AppFont.GOOGLE_SANS_FLEX)
                            MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerLow
                    )
                    .clickable { onFontSelected(AppFont.GOOGLE_SANS_FLEX) },
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "Google Sans Flex",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold,
                        fontFamily = GoogleSansFlexHeadingFamily,
                        maxLines = 1,
                        color = if (currentFont == AppFont.GOOGLE_SANS_FLEX)
                            MaterialTheme.colorScheme.onSecondaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = stringResource(R.string.appearance_font_google_sans_flex_subtitle),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = GoogleSansFlexHeadingFamily,
                        color = if (currentFont == AppFont.GOOGLE_SANS_FLEX)
                            MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.7f)
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

// --- Color lookup functions ---

@Composable
private fun getAccentColorForDisplay(accent: AccentColor, isDark: Boolean): Color {
    return if (isDark) {
        when (accent) {
            AccentColor.ROSE -> RosePine_Rose
            AccentColor.IRIS -> RosePine_Iris
            AccentColor.PINE -> RosePine_Pine
            AccentColor.GOLD -> RosePine_Gold
            AccentColor.LOVE -> RosePine_Love
            AccentColor.FOAM -> RosePine_Foam
            AccentColor.MUTED -> RosePine_Muted
            AccentColor.SUBTLE -> RosePine_Subtle
            AccentColor.TEXT -> RosePine_Text
            AccentColor.HIGHLIGHT -> RosePine_Highlight
            AccentColor.SURFACE -> RosePine_Surface
            AccentColor.OVERLAY -> RosePine_Overlay
        }
    } else {
        when (accent) {
            AccentColor.ROSE -> Dawn_Rose
            AccentColor.IRIS -> Dawn_Iris
            AccentColor.PINE -> Dawn_Pine
            AccentColor.GOLD -> Dawn_Gold
            AccentColor.LOVE -> Dawn_Love
            AccentColor.FOAM -> Dawn_Foam
            AccentColor.MUTED -> Dawn_Muted
            AccentColor.SUBTLE -> Dawn_Subtle
            AccentColor.TEXT -> Dawn_Text
            AccentColor.HIGHLIGHT -> Dawn_Highlight
            AccentColor.SURFACE -> Dawn_Surface
            AccentColor.OVERLAY -> Dawn_Overlay
        }
    }
}

@Composable
private fun getSecondaryColorForDisplay(accent: AccentColor, isDark: Boolean): Color {
    return if (isDark) {
        when (accent) {
            AccentColor.ROSE -> RosePine_Rose_secondary
            AccentColor.IRIS -> RosePine_Iris_secondary
            AccentColor.PINE -> RosePine_Pine_secondary
            AccentColor.GOLD -> RosePine_Gold_secondary
            AccentColor.LOVE -> RosePine_Love_secondary
            AccentColor.FOAM -> RosePine_Foam_secondary
            AccentColor.MUTED -> RosePine_Muted_secondary
            AccentColor.SUBTLE -> RosePine_Subtle_secondary
            AccentColor.TEXT -> RosePine_Text_secondary
            AccentColor.HIGHLIGHT -> RosePine_Highlight_secondary
            AccentColor.SURFACE -> RosePine_Surface_secondary
            AccentColor.OVERLAY -> RosePine_Overlay_secondary
        }
    } else {
        when (accent) {
            AccentColor.ROSE -> Dawn_Rose_secondary
            AccentColor.IRIS -> Dawn_Iris_secondary
            AccentColor.PINE -> Dawn_Pine_secondary
            AccentColor.GOLD -> Dawn_Gold_secondary
            AccentColor.LOVE -> Dawn_Love_secondary
            AccentColor.FOAM -> Dawn_Foam_secondary
            AccentColor.MUTED -> Dawn_Muted_secondary
            AccentColor.SUBTLE -> Dawn_Subtle_secondary
            AccentColor.TEXT -> Dawn_Text_secondary
            AccentColor.HIGHLIGHT -> Dawn_Highlight_secondary
            AccentColor.SURFACE -> Dawn_Surface_secondary
            AccentColor.OVERLAY -> Dawn_Overlay_secondary
        }
    }
}

@Composable
private fun getTertiaryColorForDisplay(accent: AccentColor, isDark: Boolean): Color {
    return if (isDark) {
        when (accent) {
            AccentColor.ROSE -> RosePine_Rose_tertiary
            AccentColor.IRIS -> RosePine_Iris_tertiary
            AccentColor.PINE -> RosePine_Pine_tertiary
            AccentColor.GOLD -> RosePine_Gold_tertiary
            AccentColor.LOVE -> RosePine_Love_tertiary
            AccentColor.FOAM -> RosePine_Foam_tertiary
            AccentColor.MUTED -> RosePine_Muted_tertiary
            AccentColor.SUBTLE -> RosePine_Subtle_tertiary
            AccentColor.TEXT -> RosePine_Text_tertiary
            AccentColor.HIGHLIGHT -> RosePine_Highlight_tertiary
            AccentColor.SURFACE -> RosePine_Surface_tertiary
            AccentColor.OVERLAY -> RosePine_Overlay_tertiary
        }
    } else {
        when (accent) {
            AccentColor.ROSE -> Dawn_Rose_tertiary
            AccentColor.IRIS -> Dawn_Iris_tertiary
            AccentColor.PINE -> Dawn_Pine_tertiary
            AccentColor.GOLD -> Dawn_Gold_tertiary
            AccentColor.LOVE -> Dawn_Love_tertiary
            AccentColor.FOAM -> Dawn_Foam_tertiary
            AccentColor.MUTED -> Dawn_Muted_tertiary
            AccentColor.SUBTLE -> Dawn_Subtle_tertiary
            AccentColor.TEXT -> Dawn_Text_tertiary
            AccentColor.HIGHLIGHT -> Dawn_Highlight_tertiary
            AccentColor.SURFACE -> Dawn_Surface_tertiary
            AccentColor.OVERLAY -> Dawn_Overlay_tertiary
        }
    }
}
