package com.pennywiseai.tracker.presentation.finbrain

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.data.finbrain.FinancialBrainRepository
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.domain.finbrain.AlertToggles
import com.pennywiseai.tracker.domain.finbrain.BudgetingModelCatalog
import com.pennywiseai.tracker.domain.finbrain.BudgetingModelId
import com.pennywiseai.tracker.domain.finbrain.BudgetingModelSpec
import com.pennywiseai.tracker.domain.finbrain.CityCostSnapshot
import com.pennywiseai.tracker.domain.finbrain.CityCostSource
import com.pennywiseai.tracker.domain.finbrain.CityTier
import com.pennywiseai.tracker.domain.finbrain.ExpenseBucket
import com.pennywiseai.tracker.domain.finbrain.FinBrainProfile
import com.pennywiseai.tracker.domain.finbrain.FinBrainSnapshot
import com.pennywiseai.tracker.domain.finbrain.SinkingFundItem
import com.pennywiseai.tracker.domain.finbrain.WorldCityEntry
import com.pennywiseai.tracker.worker.FinancialBrainAdvisoryWorker
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import javax.inject.Inject

data class FinancialBrainConfigUiState(
    val isLoading: Boolean = true,
    val isDemoMode: Boolean = false,
    val profile: FinBrainProfile = FinBrainProfile(),
    val snapshot: FinBrainSnapshot? = null,
    val trackedLiquidCash: Double = 0.0,
    val expenseCategories: List<String> = emptyList(),
    val cityQuery: String = "",
    val citySuggestions: List<WorldCityEntry> = emptyList(),
    val isDetectingCity: Boolean = false,
    val isRefreshingOnline: Boolean = false,
    val hasLocationPermission: Boolean = false,
    val hasInternetConnection: Boolean = false,
    val statusMessage: String? = null,
    val allModels: List<BudgetingModelSpec> = BudgetingModelCatalog.MODELS
)

@HiltViewModel
class FinancialBrainConfigViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: FinancialBrainRepository,
    private val userPreferencesRepository: UserPreferencesRepository
) : ViewModel() {

    private data class EphemeralUiState(
        val cityQuery: String? = null,
        val citySuggestions: List<WorldCityEntry> = emptyList(),
        val isDetectingCity: Boolean = false,
        val isRefreshingOnline: Boolean = false,
        val statusMessage: String? = null
    )

    private val ephemeral = MutableStateFlow(EphemeralUiState())

    val uiState: StateFlow<FinancialBrainConfigUiState> = combine(
        repository.state,
        ephemeral
    ) { data, eph ->
        val profile = data.snapshot.profile
        val query = eph.cityQuery ?: profile.cityName.orEmpty()
        FinancialBrainConfigUiState(
            isLoading = false,
            isDemoMode = data.isDemoMode,
            profile = profile,
            snapshot = data.snapshot,
            trackedLiquidCash = data.trackedLiquidCash,
            expenseCategories = data.expenseCategoryNames,
            cityQuery = query,
            citySuggestions = eph.citySuggestions,
            isDetectingCity = eph.isDetectingCity,
            isRefreshingOnline = eph.isRefreshingOnline,
            hasLocationPermission = repository.hasLocationPermission(),
            hasInternetConnection = repository.hasInternetConnection(),
            statusMessage = eph.statusMessage
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = FinancialBrainConfigUiState()
    )

    fun setEnabled(enabled: Boolean) {
        viewModelScope.launch {
            val state = uiState.value
            if (state.isDemoMode) {
                repository.updateDemoProfile { it.copy(enabled = enabled) }
                return@launch
            }
            userPreferencesRepository.setFinBrainEnabled(enabled)
            FinancialBrainAdvisoryWorker.sync(context, enabled && state.profile.isProfileComplete)
        }
    }

    fun setOnlineEnrichmentEnabled(enabled: Boolean) {
        viewModelScope.launch {
            val state = uiState.value
            if (state.isDemoMode) {
                repository.updateDemoProfile { it.copy(onlineEnrichmentEnabled = enabled) }
                return@launch
            }
            userPreferencesRepository.setFinBrainOnlineEnrichmentEnabled(enabled)
            if (enabled) {
                refreshOnlineIndicesNow()
            }
        }
    }

    fun setBirthdate(date: LocalDate) {
        viewModelScope.launch {
            if (uiState.value.isDemoMode) {
                repository.updateDemoProfile { it.copy(birthdate = date) }
            } else {
                userPreferencesRepository.setFinBrainBirthdate(date)
            }
        }
    }

    fun onCityQueryChanged(query: String) {
        ephemeral.update { it.copy(cityQuery = query) }
        viewModelScope.launch {
            val matches = if (query.isBlank()) {
                emptyList()
            } else {
                repository.searchWorldCities(query, limit = 8)
            }
            ephemeral.update { it.copy(citySuggestions = matches) }
        }
    }

    fun selectWorldCity(entry: WorldCityEntry) {
        val snapshot = CityCostSnapshot(
            cityName = entry.city,
            country = entry.country,
            tier = entry.tier,
            costOfLivingIndex = entry.costOfLivingIndex,
            rentIndex = entry.rentIndex,
            source = CityCostSource.BUNDLED,
            updatedAtEpochMs = System.currentTimeMillis()
        )
        ephemeral.update {
            it.copy(
                cityQuery = entry.city,
                citySuggestions = emptyList(),
                statusMessage = "City set to ${entry.city}, ${entry.country} (Tier ${entry.tier.level})"
            )
        }
        viewModelScope.launch {
            if (uiState.value.isDemoMode) {
                repository.updateDemoProfile {
                    it.copy(
                        cityName = entry.city,
                        cityCountry = entry.country,
                        cityTier = entry.tier,
                        isManualTier = false,
                        cityCostSnapshot = snapshot
                    )
                }
                return@launch
            }
            userPreferencesRepository.setFinBrainCitySelection(
                cityName = entry.city,
                country = entry.country,
                tier = entry.tier,
                isManualTier = false,
                snapshot = snapshot
            )
            if (uiState.value.profile.onlineEnrichmentEnabled) {
                ephemeral.update { it.copy(isRefreshingOnline = true) }
                val live = repository.refreshCityAndFxOnlineIfAllowed()
                ephemeral.update {
                    it.copy(
                        isRefreshingOnline = false,
                        statusMessage = if (live != null) {
                            "Updated ${live.cityName} tier & Numbeo indices (COLI ${live.costOfLivingIndex?.toInt() ?: "--"})"
                        } else {
                            it.statusMessage
                        }
                    )
                }
            }
        }
    }

    fun selectOtherManualTier(tier: CityTier) {
        ephemeral.update {
            it.copy(
                cityQuery = "",
                citySuggestions = emptyList(),
                statusMessage = null
            )
        }
        viewModelScope.launch {
            if (uiState.value.isDemoMode) {
                repository.updateDemoProfile {
                    it.copy(
                        cityName = null,
                        cityCountry = null,
                        cityTier = tier,
                        isManualTier = true,
                        cityCostSnapshot = null
                    )
                }
            } else {
                userPreferencesRepository.setFinBrainManualTier(tier)
            }
        }
    }

    fun detectCityFromLocation() {
        if (uiState.value.isDemoMode) {
            ephemeral.update { it.copy(statusMessage = "Location detection is disabled in Demo Mode.") }
            return
        }
        if (!repository.hasLocationPermission()) {
            return
        }
        viewModelScope.launch {
            ephemeral.update { it.copy(isDetectingCity = true) }
            val result = repository.detectAndApplyCityIfPermitted()
            ephemeral.update {
                it.copy(
                    isDetectingCity = false,
                    cityQuery = result?.cityName ?: it.cityQuery,
                    citySuggestions = emptyList(),
                    statusMessage = if (result != null) {
                        "Detected ${result.cityName}, ${result.country} (Tier ${result.tier.level})"
                    } else {
                        "No recent city location available on device. Please search your city or pick Other."
                    }
                )
            }
        }
    }

    fun refreshOnlineIndicesNow() {
        if (uiState.value.isDemoMode) return
        viewModelScope.launch {
            ephemeral.update { it.copy(isRefreshingOnline = true) }
            val live = repository.refreshCityAndFxOnlineIfAllowed()
            ephemeral.update {
                it.copy(
                    isRefreshingOnline = false,
                    statusMessage = if (live != null) {
                        "Refreshed Numbeo indices for ${live.cityName}: Tier ${live.tier.level}"
                    } else if (!repository.hasInternetConnection()) {
                        "Offline — using cached & bundled city tiers and FX rates."
                    } else {
                        "Using bundled offline city tier & cached FX rates."
                    }
                )
            }
        }
    }

    fun setLiquidCash(amount: Double?) {
        viewModelScope.launch {
            if (uiState.value.isDemoMode) {
                repository.updateDemoProfile { it.copy(liquidCash = amount?.coerceAtLeast(0.0)) }
            } else {
                userPreferencesRepository.setFinBrainLiquidCash(amount)
            }
        }
    }

    fun useTrackedAppLiquidCash() {
        viewModelScope.launch {
            val tracked = repository.computeTrackedLiquidCash()
            if (uiState.value.isDemoMode) {
                repository.updateDemoProfile { it.copy(liquidCash = tracked) }
            } else {
                userPreferencesRepository.setFinBrainLiquidCash(tracked)
            }
            ephemeral.update { it.copy(statusMessage = "Synced liquid cash from Savings, Checking & Cash accounts.") }
        }
    }

    fun selectModel(modelId: BudgetingModelId) {
        viewModelScope.launch {
            if (uiState.value.isDemoMode) {
                repository.updateDemoProfile { it.copy(activeModel = modelId) }
            } else {
                userPreferencesRepository.setFinBrainActiveModel(modelId)
            }
        }
    }

    fun toggleHousingCategory(category: String) {
        viewModelScope.launch {
            val current = uiState.value.profile.ceilingMapping.housingCategories
            val updated = if (category in current) current - category else current + category
            if (uiState.value.isDemoMode) {
                repository.updateDemoProfile {
                    it.copy(ceilingMapping = it.ceilingMapping.copy(housingCategories = updated))
                }
            } else {
                userPreferencesRepository.setFinBrainHousingCategories(updated)
            }
        }
    }

    fun toggleDebtEmiCategory(category: String) {
        viewModelScope.launch {
            val current = uiState.value.profile.ceilingMapping.debtEmiCategories
            val updated = if (category in current) current - category else current + category
            if (uiState.value.isDemoMode) {
                repository.updateDemoProfile {
                    it.copy(ceilingMapping = it.ceilingMapping.copy(debtEmiCategories = updated))
                }
            } else {
                userPreferencesRepository.setFinBrainDebtEmiCategories(updated)
            }
        }
    }

    fun updateAlertToggles(toggles: AlertToggles) {
        viewModelScope.launch {
            if (uiState.value.isDemoMode) {
                repository.updateDemoProfile { it.copy(alerts = toggles) }
            } else {
                userPreferencesRepository.setFinBrainAlertToggles(toggles)
            }
        }
    }

    fun resetDemoProfile() {
        val tracked = uiState.value.trackedLiquidCash
        repository.resetDemoProfile(tracked)
        ephemeral.update { it.copy(cityQuery = null, citySuggestions = emptyList(), statusMessage = "Demo Financial Brain profile reset.") }
    }

    fun addSinkingFund(
        name: String,
        replacementCost: Double,
        lifespanMonths: Int,
        bucket: ExpenseBucket
    ) {
        val cleanName = name.trim()
        if (cleanName.isBlank() || replacementCost <= 0.0 || lifespanMonths <= 0) return
        val item = SinkingFundItem(
            id = "sf_${System.currentTimeMillis()}_${cleanName.lowercase().hashCode()}",
            name = cleanName,
            replacementCost = replacementCost,
            lifespanMonths = lifespanMonths,
            bucket = bucket
        )
        viewModelScope.launch {
            repository.addOrUpdateSinkingFund(item)
        }
    }

    fun removeSinkingFund(id: String) {
        viewModelScope.launch {
            repository.removeSinkingFund(id)
        }
    }

    fun clearStatusMessage() {
        ephemeral.update { it.copy(statusMessage = null) }
    }
}
