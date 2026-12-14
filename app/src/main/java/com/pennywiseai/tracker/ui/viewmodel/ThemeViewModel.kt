package com.pennywiseai.tracker.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.data.preferences.AccentColor
import com.pennywiseai.tracker.data.preferences.AppFont
import com.pennywiseai.tracker.data.preferences.UiDensity
import com.pennywiseai.tracker.data.preferences.CoverStyle
import com.pennywiseai.tracker.data.preferences.NavBarStyle
import com.pennywiseai.tracker.data.preferences.ThemeStyle
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.preferences.TrackingOnlyAccountsStore
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.CategoryRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.presentation.common.AccountOption
import com.pennywiseai.tracker.presentation.common.TimePeriod
import com.pennywiseai.tracker.presentation.common.TransactionTypeFilter
import com.pennywiseai.tracker.presentation.common.accountOptions
import com.pennywiseai.tracker.presentation.common.isCategoryCompatibleWithType
import com.pennywiseai.tracker.presentation.analytics.TrendGranularity
import com.pennywiseai.tracker.presentation.analytics.resolveLeastDeviatedGranularity
import com.pennywiseai.tracker.presentation.analytics.resolveLeastDeviatedPeriod
import com.pennywiseai.tracker.presentation.analytics.wouldProduceSingleBucket
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ThemeViewModel @Inject constructor(
    private val userPreferencesRepository: UserPreferencesRepository,
    private val categoryRepository: CategoryRepository,
    private val accountBalanceRepository: AccountBalanceRepository,
    private val tagRepository: TagRepository,
    private val ignoredAccountsStore: IgnoredAccountsStore,
    private val trackingOnlyAccountsStore: TrackingOnlyAccountsStore
) : ViewModel() {

    val availableCategories: StateFlow<List<String>> = combine(
        categoryRepository.getAllCategories(),
        userPreferencesRepository.defaultTransactionTypes
    ) { cats, types ->
        val activeTypes = types.mapNotNull { name ->
            try { TransactionTypeFilter.valueOf(name) } catch (_: Exception) { null }
        }.toSet()
        val compatible = if (activeTypes.isEmpty() || TransactionTypeFilter.ALL in activeTypes) {
            cats
        } else {
            cats.filter { cat -> activeTypes.any { type -> isCategoryCompatibleWithType(cat, type) } }
        }
        compatible.map { it.name }.distinct().sorted()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        viewModelScope.launch {
            val types = userPreferencesRepository.defaultTransactionTypes.first()
            val cats = userPreferencesRepository.defaultCategories.first()
            if (cats.isNotEmpty()) {
                val activeTypes = types.mapNotNull { name ->
                    try { TransactionTypeFilter.valueOf(name) } catch (_: Exception) { null }
                }.toSet()
                if (activeTypes.isNotEmpty() && TransactionTypeFilter.ALL !in activeTypes) {
                    val allCats = categoryRepository.getAllCategories().first()
                    val compatibleCats = allCats.filter { cat ->
                        activeTypes.any { type -> isCategoryCompatibleWithType(cat, type) }
                    }.map { it.name }.toSet()
                    val hasIncompatible = cats.any { cat ->
                        cat !in compatibleCats && !cat.equals("Others", ignoreCase = true)
                    }
                    if (hasIncompatible) {
                        userPreferencesRepository.updateDefaultCategories(emptySet())
                    }
                }
            }

            val periodName = userPreferencesRepository.defaultPeriod.first()
            val granName = userPreferencesRepository.defaultTrendGranularity.first()
            val period = try { TimePeriod.valueOf(periodName) } catch (_: Exception) { TimePeriod.THIS_MONTH }
            val gran = try { TrendGranularity.valueOf(granName) } catch (_: Exception) { TrendGranularity.WEEKLY }
            val cycleStartDay = userPreferencesRepository.getBudgetCycleStartDay()
            if (wouldProduceSingleBucket(period, null, gran, cycleStartDay)) {
                val adjustedGran = resolveLeastDeviatedGranularity(period, null, gran, cycleStartDay)
                userPreferencesRepository.updateDefaultTrendGranularity(adjustedGran.name)
            }
        }
    }

    val availableTags: StateFlow<List<String>> = tagRepository.observeAllTagNames()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val accountOptions: StateFlow<List<AccountOption>> =
        combine(
            accountBalanceRepository.getAllLatestBalances(),
            ignoredAccountsStore.keysFlow,
            trackingOnlyAccountsStore.keysFlow
        ) { balances, ignored, trackingOnly ->
            val visibleBalances = balances.filter { account ->
                val key = "${account.bankName}_${account.accountLast4}"
                key !in ignored && key !in trackingOnly
            }
            accountOptions(visibleBalances)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val themeUiState: StateFlow<ThemeUiState> = userPreferencesRepository.userPreferences
        .map { preferences ->
            ThemeUiState(
                isLoading = false,
                isDarkTheme = preferences.isDarkThemeEnabled,
                isDynamicColorEnabled = preferences.isDynamicColorEnabled,
                themeStyle = preferences.themeStyle,
                accentColor = preferences.accentColor,
                isAmoledMode = preferences.isAmoledMode,
                hideStatusBar = preferences.hideStatusBar,
                appFont = preferences.appFont,
                uiDensity = preferences.uiDensity,
                odometerAnimationsEnabled = preferences.odometerAnimationsEnabled,
                circularThemeRevealEnabled = preferences.circularThemeRevealEnabled,
                hasSkippedSmsPermission = preferences.hasSkippedSmsPermission,
                blurEffectsEnabled = preferences.blurEffectsEnabled,
                navBarStyle = preferences.navBarStyle,
                hiddenNavTabs = preferences.hiddenNavTabs,
                coverStyle = preferences.coverStyle,
                hasCompletedOnboarding = preferences.hasCompletedOnboarding,
                userName = preferences.userName,
                profileImageUri = preferences.profileImageUri,
                profileBackgroundColor = preferences.profileBackgroundColor,
                defaultTransactionTypes = preferences.defaultTransactionTypes,
                defaultPeriod = preferences.defaultPeriod,
                defaultTrendGranularity = preferences.defaultTrendGranularity,
                defaultGroupBy = preferences.defaultGroupBy,
                defaultCategories = preferences.defaultCategories,
                defaultAccounts = preferences.defaultAccounts,
                defaultTags = preferences.defaultTags
            )
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = ThemeUiState()
        )

    fun updateDarkTheme(enabled: Boolean?) {
        viewModelScope.launch {
            userPreferencesRepository.updateDarkThemeEnabled(enabled)
        }
    }

    fun updateDynamicColor(enabled: Boolean) {
        viewModelScope.launch {
            userPreferencesRepository.updateDynamicColorEnabled(enabled)
        }
    }

    fun updateThemeStyle(themeStyle: ThemeStyle) {
        viewModelScope.launch {
            userPreferencesRepository.updateThemeStyle(themeStyle)
        }
    }

    fun updateAccentColor(accentColor: AccentColor) {
        viewModelScope.launch {
            userPreferencesRepository.updateAccentColor(accentColor)
        }
    }

    fun updateAmoledMode(enabled: Boolean) {
        viewModelScope.launch {
            userPreferencesRepository.updateAmoledMode(enabled)
        }
    }

    fun setHideStatusBar(hide: Boolean) {
        viewModelScope.launch {
            userPreferencesRepository.updateHideStatusBar(hide)
        }
    }

    fun updateAppFont(appFont: AppFont) {
        viewModelScope.launch {
            userPreferencesRepository.updateAppFont(appFont)
        }
    }

    fun updateUiDensity(uiDensity: UiDensity) {
        viewModelScope.launch {
            userPreferencesRepository.updateUiDensity(uiDensity)
        }
    }

    fun updateOdometerAnimationsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            userPreferencesRepository.updateOdometerAnimationsEnabled(enabled)
        }
    }

    fun updateCircularThemeRevealEnabled(enabled: Boolean) {
        viewModelScope.launch {
            userPreferencesRepository.updateCircularThemeRevealEnabled(enabled)
        }
    }

    fun updateBlurEffects(enabled: Boolean) {
        viewModelScope.launch {
            userPreferencesRepository.updateBlurEffectsEnabled(enabled)
        }
    }

    fun updateNavBarStyle(style: NavBarStyle) {
        viewModelScope.launch {
            userPreferencesRepository.updateNavBarStyle(style)
        }
    }

    fun setNavTabVisible(route: String, visible: Boolean) {
        viewModelScope.launch {
            userPreferencesRepository.setNavTabHidden(route, hidden = !visible)
        }
    }

    fun updateCoverStyle(style: CoverStyle) {
        viewModelScope.launch {
            userPreferencesRepository.updateCoverStyle(style)
        }
    }

    fun markOnboardingCompleted() {
        viewModelScope.launch {
            userPreferencesRepository.updateHasCompletedOnboarding(true)
        }
    }

    fun updateDefaultTransactionTypes(types: Set<String>) {
        viewModelScope.launch {
            userPreferencesRepository.updateDefaultTransactionTypes(types)
            val currentCats = userPreferencesRepository.defaultCategories.first()
            if (currentCats.isNotEmpty()) {
                val activeTypes = types.mapNotNull { name ->
                    try { TransactionTypeFilter.valueOf(name) } catch (_: Exception) { null }
                }.toSet()
                if (activeTypes.isNotEmpty() && TransactionTypeFilter.ALL !in activeTypes) {
                    val allCats = categoryRepository.getAllCategories().first()
                    val compatibleCats = allCats.filter { cat ->
                        activeTypes.any { type -> isCategoryCompatibleWithType(cat, type) }
                    }.map { it.name }.toSet()
                    val hasIncompatible = currentCats.any { cat ->
                        cat !in compatibleCats && !cat.equals("Others", ignoreCase = true)
                    }
                    if (hasIncompatible) {
                        userPreferencesRepository.updateDefaultCategories(emptySet())
                    }
                }
            }
        }
    }

    fun updateDefaultPeriod(period: String) {
        viewModelScope.launch {
            val newPeriod = try { TimePeriod.valueOf(period) } catch (_: Exception) { TimePeriod.THIS_MONTH }
            val currentGranName = userPreferencesRepository.defaultTrendGranularity.first()
            val currentGran = try { TrendGranularity.valueOf(currentGranName) } catch (_: Exception) { TrendGranularity.WEEKLY }
            val cycleStartDay = userPreferencesRepository.getBudgetCycleStartDay()
            val adjustedGran = resolveLeastDeviatedGranularity(newPeriod, null, currentGran, cycleStartDay)
            userPreferencesRepository.updateDefaultPeriod(newPeriod.name)
            if (adjustedGran != currentGran) {
                userPreferencesRepository.updateDefaultTrendGranularity(adjustedGran.name)
            }
        }
    }

    fun updateDefaultTrendGranularity(granularity: String) {
        viewModelScope.launch {
            val newGran = try { TrendGranularity.valueOf(granularity) } catch (_: Exception) { TrendGranularity.WEEKLY }
            val currentPeriodName = userPreferencesRepository.defaultPeriod.first()
            val currentPeriod = try { TimePeriod.valueOf(currentPeriodName) } catch (_: Exception) { TimePeriod.THIS_MONTH }
            val cycleStartDay = userPreferencesRepository.getBudgetCycleStartDay()
            val adjustedPeriod = resolveLeastDeviatedPeriod(currentPeriod, null, newGran, cycleStartDay)
            userPreferencesRepository.updateDefaultTrendGranularity(newGran.name)
            if (adjustedPeriod != currentPeriod) {
                userPreferencesRepository.updateDefaultPeriod(adjustedPeriod.name)
            }
        }
    }

    fun updateDefaultGroupBy(groupBy: String) {
        viewModelScope.launch {
            userPreferencesRepository.saveAnalyticsGroupBy(groupBy)
        }
    }

    fun updateDefaultCategories(categories: Set<String>) {
        viewModelScope.launch {
            userPreferencesRepository.updateDefaultCategories(categories)
        }
    }

    fun updateDefaultAccounts(accounts: Set<String>) {
        viewModelScope.launch {
            userPreferencesRepository.updateDefaultAccounts(accounts)
        }
    }

    fun updateDefaultTags(tags: Set<String>) {
        viewModelScope.launch {
            userPreferencesRepository.updateDefaultTags(tags)
        }
    }
}

data class ThemeUiState(
    val isLoading: Boolean = true,
    val isDarkTheme: Boolean? = null, // null = follow system
    val isDynamicColorEnabled: Boolean = false,
    val themeStyle: ThemeStyle = ThemeStyle.DYNAMIC,
    val accentColor: AccentColor = AccentColor.SURFACE,
    val isAmoledMode: Boolean = false,
    val hideStatusBar: Boolean = false,
    val appFont: AppFont = AppFont.SYSTEM,
    val uiDensity: UiDensity = UiDensity.COMPACT,
    val odometerAnimationsEnabled: Boolean = true,
    val circularThemeRevealEnabled: Boolean = true,
    val hasSkippedSmsPermission: Boolean = false,
    val blurEffectsEnabled: Boolean = false,
    val navBarStyle: NavBarStyle = NavBarStyle.NORMAL,
    val hiddenNavTabs: Set<String> = emptySet(),
    val coverStyle: CoverStyle = CoverStyle.FOREST,
    val hasCompletedOnboarding: Boolean = false,
    val userName: String = "User",
    val profileImageUri: String? = null,
    val profileBackgroundColor: Int = 0,
    val defaultTransactionTypes: Set<String> = setOf("EXPENSE"),
    val defaultPeriod: String = "THIS_MONTH",
    val defaultTrendGranularity: String = "WEEKLY",
    val defaultGroupBy: String = "CATEGORY",
    val defaultCategories: Set<String> = emptySet(),
    val defaultAccounts: Set<String> = emptySet(),
    val defaultTags: Set<String> = emptySet()
)
