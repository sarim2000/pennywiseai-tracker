package com.pennywiseai.tracker.presentation.finbrain

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.data.finbrain.FinancialBrainRepository
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.domain.finbrain.BudgetingModelCatalog
import com.pennywiseai.tracker.domain.finbrain.BudgetingModelId
import com.pennywiseai.tracker.domain.finbrain.CityCostSnapshot
import com.pennywiseai.tracker.domain.finbrain.CityCostSource
import com.pennywiseai.tracker.domain.finbrain.CityTier
import com.pennywiseai.tracker.domain.finbrain.EligibilityResult
import com.pennywiseai.tracker.domain.finbrain.ExpenseBucket
import com.pennywiseai.tracker.domain.finbrain.FinBrainSnapshot
import com.pennywiseai.tracker.domain.finbrain.PurchaseEligibilitySolver
import com.pennywiseai.tracker.domain.finbrain.PurchaseKind
import com.pennywiseai.tracker.domain.finbrain.SinkingFundItem
import com.pennywiseai.tracker.domain.finbrain.WhatIfParams
import com.pennywiseai.tracker.domain.finbrain.WhatIfResult
import com.pennywiseai.tracker.domain.finbrain.WorldCityEntry
import com.pennywiseai.tracker.utils.CurrencyFormatter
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
import java.math.BigDecimal
import java.time.LocalDate
import javax.inject.Inject
import kotlin.math.abs

data class QuickSetupDraft(
    val birthdate: LocalDate? = null,
    val cityQuery: String = "",
    val citySuggestions: List<WorldCityEntry> = emptyList(),
    val selectedCity: WorldCityEntry? = null,
    val useManualTier: Boolean = false,
    val manualTier: CityTier = CityTier.TIER_2,
    val liquidCashInput: String = "",
    val isDetectingCity: Boolean = false,
    val statusMessage: String? = null,
    val showMissingErrors: Boolean = false,
    val validationAttempt: Int = 0
) {
    val isBirthdateMissing: Boolean
        get() = showMissingErrors && birthdate == null

    val isCityMissing: Boolean
        get() = showMissingErrors && !useManualTier && selectedCity == null

    val isLiquidCashMissing: Boolean
        get() = showMissingErrors && (liquidCashInput.toDoubleOrNull()?.let { it >= 0.0 } != true)

    val canComplete: Boolean
        get() = birthdate != null &&
            (liquidCashInput.toDoubleOrNull()?.let { it >= 0.0 } == true) &&
            (useManualTier || selectedCity != null)
}

data class FinancialBrainEligibilityUiState(
    val isLoading: Boolean = true,
    val isDemoMode: Boolean = false,
    val hasTransactions: Boolean = true,
    val requiresQuickSetup: Boolean = false,
    val isBrainDisabledButComplete: Boolean = false,
    val trackedLiquidCash: Double = 0.0,
    val hasLocationPermission: Boolean = false,
    val snapshot: FinBrainSnapshot? = null,
    val purchaseAmountInput: String = "",
    val purchaseKind: PurchaseKind = PurchaseKind.WANT_GENERAL,
    val whatIfWantsCutInput: String = "",
    val whatIfUseAccelerated70: Boolean = false,
    val whatIfTargetMonthsInput: String = "",
    val eligibilityResult: EligibilityResult? = null,
    val whatIfResult: WhatIfResult? = null,
    val quickSetup: QuickSetupDraft = QuickSetupDraft(),
    val tuningBannerText: String? = null,
    val cashSanityNudgeText: String? = null,
    val transientMessage: String? = null
)

@HiltViewModel
class FinancialBrainEligibilityViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: FinancialBrainRepository,
    private val userPreferencesRepository: UserPreferencesRepository
) : ViewModel() {

    private data class CalculatorInputs(
        val purchaseAmountInput: String = "",
        val purchaseKind: PurchaseKind = PurchaseKind.WANT_GENERAL,
        val whatIfWantsCutInput: String = "",
        val whatIfUseAccelerated70: Boolean = false,
        val whatIfTargetMonthsInput: String = "",
        val transientMessage: String? = null
    )

    private val calcInputs = MutableStateFlow(CalculatorInputs())
    private val setupDraft = MutableStateFlow(QuickSetupDraft())

    val uiState: StateFlow<FinancialBrainEligibilityUiState> = combine(
        repository.state,
        calcInputs,
        setupDraft,
        userPreferencesRepository.finBrainTuningBannerDismissed,
        userPreferencesRepository.finBrainCashNudgeDismissedAt
    ) { data, inputs, draft, tuningDismissed, cashDismissedAt ->
        val snapshot = data.snapshot
        val profile = snapshot.profile
        val complete = profile.isProfileComplete
        val setupRequired = !data.isDemoMode && !complete
        val disabledOnly = !data.isDemoMode && complete && !profile.enabled

        val amount = inputs.purchaseAmountInput.toDoubleOrNull()?.takeIf { it > 0.0 }
        val wantsCut = inputs.whatIfWantsCutInput.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
        val targetMonths = inputs.whatIfTargetMonthsInput.toIntOrNull()?.takeIf { it > 0 }

        val eligibility = amount?.let {
            PurchaseEligibilitySolver.evaluate(
                snapshot = snapshot,
                purchaseAmount = it,
                monthlyWantsCut = 0.0,
                purchaseKind = inputs.purchaseKind
            )
        }
        val whatIf = amount?.let {
            PurchaseEligibilitySolver.evaluateWhatIf(
                snapshot = snapshot,
                params = WhatIfParams(
                    purchaseAmount = it,
                    useAccelerated70 = inputs.whatIfUseAccelerated70,
                    monthlyWantsCut = wantsCut,
                    targetMonths = targetMonths,
                    purchaseKind = inputs.purchaseKind
                )
            )
        }

        // Pre-seed setup draft from partial saved preferences if the user started setup before.
        val mergedDraft = draft.copy(
            birthdate = draft.birthdate ?: profile.birthdate,
            liquidCashInput = draft.liquidCashInput.ifBlank {
                profile.liquidCash?.toLong()?.toString() ?: ""
            },
            cityQuery = draft.cityQuery.ifBlank { profile.cityName.orEmpty() }
        )

        val nowMs = System.currentTimeMillis()
        val cashNudgeRecentlyDismissed = cashDismissedAt != null && (nowMs - cashDismissedAt) < 14L * 86_400_000L
        val cashSanityNudge = if (!data.isDemoMode && !setupRequired && !disabledOnly && !cashNudgeRecentlyDismissed) {
            val manualCash = profile.liquidCash
            val trackedCash = data.trackedLiquidCash
            if (manualCash != null && trackedCash > 0.0) {
                val diff = abs(manualCash - trackedCash)
                val driftRatio = diff / trackedCash
                val daysOld = profile.liquidCashUpdatedAtEpochMs?.takeIf { it > 0L }?.let {
                    ((nowMs - it) / 86_400_000L).toInt()
                }
                val trackedFmt = CurrencyFormatter.formatCurrency(
                    BigDecimal.valueOf(trackedCash),
                    snapshot.currencyCode,
                    maskIfHidden = false
                )
                when {
                    manualCash <= 0.0 && trackedCash >= 5_000.0 ->
                        "Liquid Cash is 0 while app accounts hold $trackedFmt. Refresh in Settings →"
                    daysOld != null && daysOld >= 30 && driftRatio >= 0.25 && diff >= 5_000.0 ->
                        "Liquid Cash was set ${daysOld}d ago and differs from tracked cash ($trackedFmt). Refresh in Settings →"
                    daysOld == null && driftRatio >= 0.35 && diff >= 10_000.0 ->
                        "Liquid Cash differs noticeably from tracked accounts ($trackedFmt). Verify in Settings →"
                    else -> null
                }
            } else {
                null
            }
        } else {
            null
        }

        val tuningBanner = if (!data.isDemoMode && !setupRequired && !disabledOnly && !tuningDismissed) {
            val parts = mutableListOf<String>()
            if (profile.activeModel == BudgetingModelId.AUTO_ADAPTIVE) {
                parts += "Model: Auto-Adaptive"
            }
            if (profile.sinkingFunds.isEmpty()) {
                parts += "0 Sinking Funds"
            }
            if (profile.isManualTier) {
                parts += "Tier ${profile.cityTier.level} manual"
            }
            if (parts.isNotEmpty()) {
                "${parts.joinToString(" · ")} · Review Settings →"
            } else {
                "Customize budgeting models, city tier & alerts in Settings →"
            }
        } else {
            null
        }

        FinancialBrainEligibilityUiState(
            isLoading = false,
            isDemoMode = data.isDemoMode,
            hasTransactions = data.hasTransactions,
            requiresQuickSetup = setupRequired,
            isBrainDisabledButComplete = disabledOnly,
            trackedLiquidCash = data.trackedLiquidCash,
            hasLocationPermission = repository.hasLocationPermission(),
            snapshot = snapshot,
            purchaseAmountInput = inputs.purchaseAmountInput,
            purchaseKind = inputs.purchaseKind,
            whatIfWantsCutInput = inputs.whatIfWantsCutInput,
            whatIfUseAccelerated70 = inputs.whatIfUseAccelerated70,
            whatIfTargetMonthsInput = inputs.whatIfTargetMonthsInput,
            eligibilityResult = eligibility,
            whatIfResult = whatIf,
            quickSetup = mergedDraft,
            tuningBannerText = tuningBanner,
            cashSanityNudgeText = cashSanityNudge,
            transientMessage = inputs.transientMessage
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = FinancialBrainEligibilityUiState()
    )

    fun onPurchaseAmountChanged(value: String) {
        val cleaned = sanitizeDecimalInput(value)
        calcInputs.update { it.copy(purchaseAmountInput = cleaned) }
    }

    fun onPurchaseKindSelected(kind: PurchaseKind) {
        calcInputs.update { it.copy(purchaseKind = kind) }
    }

    fun savePurchaseAsSinkingFund(name: String, cost: Double, months: Int, bucket: ExpenseBucket) {
        val cleanName = name.trim()
        if (cleanName.isBlank() || cost <= 0.0 || months <= 0) return
        viewModelScope.launch {
            repository.addOrUpdateSinkingFund(
                SinkingFundItem(
                    id = "sf_${System.currentTimeMillis()}",
                    name = cleanName,
                    replacementCost = cost,
                    lifespanMonths = months,
                    bucket = bucket
                )
            )
            calcInputs.update { it.copy(transientMessage = "Added \"$cleanName\" to Sinking Funds.") }
        }
    }

    fun clearTransientMessage() {
        calcInputs.update { it.copy(transientMessage = null) }
    }

    fun dismissTuningBanner() {
        viewModelScope.launch {
            userPreferencesRepository.dismissFinBrainTuningBanner()
        }
    }

    fun dismissCashSanityNudge() {
        viewModelScope.launch {
            userPreferencesRepository.dismissFinBrainCashNudge()
        }
    }

    fun onWhatIfWantsCutChanged(value: String) {
        val cleaned = sanitizeDecimalInput(value)
        calcInputs.update { it.copy(whatIfWantsCutInput = cleaned) }
    }

    fun onWhatIfWantsCutSlider(amount: Double) {
        calcInputs.update {
            it.copy(whatIfWantsCutInput = if (amount <= 0.0) "" else amount.toLong().toString())
        }
    }

    fun onWhatIfAcceleratedChanged(enabled: Boolean) {
        calcInputs.update { it.copy(whatIfUseAccelerated70 = enabled) }
    }

    fun onWhatIfTargetMonthsChanged(value: String) {
        val digits = value.filter { it.isDigit() }.take(3)
        calcInputs.update { it.copy(whatIfTargetMonthsInput = digits) }
    }

    fun enableBrain() {
        viewModelScope.launch {
            userPreferencesRepository.setFinBrainEnabled(true)
            FinancialBrainAdvisoryWorker.sync(context, true)
        }
    }

    // ── Quick-Setup actions for first-time Real Mode users ──

    fun onSetupBirthdateSelected(date: LocalDate) {
        setupDraft.update { it.copy(birthdate = date) }
    }

    fun onSetupCityQueryChanged(query: String) {
        setupDraft.update {
            it.copy(
                cityQuery = query,
                useManualTier = false,
                selectedCity = if (it.selectedCity?.city.equals(query, ignoreCase = true)) it.selectedCity else null
            )
        }
        viewModelScope.launch {
            val matches = if (query.isBlank()) emptyList() else repository.searchWorldCities(query, limit = 6)
            setupDraft.update { it.copy(citySuggestions = matches) }
        }
    }

    fun onSelectSetupCity(entry: WorldCityEntry) {
        setupDraft.update {
            it.copy(
                cityQuery = "${entry.city}, ${entry.country}",
                selectedCity = entry,
                useManualTier = false,
                citySuggestions = emptyList(),
                statusMessage = null
            )
        }
    }

    fun onSelectSetupManualTier(tier: CityTier) {
        setupDraft.update {
            it.copy(
                useManualTier = true,
                manualTier = tier,
                selectedCity = null,
                citySuggestions = emptyList(),
                cityQuery = ""
            )
        }
    }

    fun onSetupLiquidCashChanged(value: String) {
        setupDraft.update { it.copy(liquidCashInput = sanitizeDecimalInput(value)) }
    }

    fun onUseAppLiquidCashForSetup() {
        val tracked = uiState.value.trackedLiquidCash
        setupDraft.update { it.copy(liquidCashInput = tracked.toLong().toString()) }
    }

    fun onDetectSetupCity() {
        viewModelScope.launch {
            setupDraft.update { it.copy(isDetectingCity = true) }
            val result = repository.detectAndApplyCityIfPermitted()
            if (result != null) {
                setupDraft.update {
                    it.copy(
                        isDetectingCity = false,
                        cityQuery = "${result.cityName}, ${result.country}",
                        selectedCity = WorldCityEntry(
                            city = result.cityName,
                            country = result.country,
                            tier = result.tier,
                            costOfLivingIndex = result.costOfLivingIndex,
                            rentIndex = result.rentIndex
                        ),
                        useManualTier = false,
                        citySuggestions = emptyList(),
                        statusMessage = "Detected ${result.cityName}, ${result.country} (Tier ${result.tier.level})"
                    )
                }
            } else {
                setupDraft.update {
                    it.copy(
                        isDetectingCity = false,
                        statusMessage = "Could not detect city passively — search a city or select Other."
                    )
                }
            }
        }
    }

    fun completeQuickSetup() {
        val draft = uiState.value.quickSetup
        if (!draft.canComplete) {
            val missingMessage = when {
                draft.birthdate == null -> "Please enter Birthdate first"
                !draft.useManualTier && draft.selectedCity == null -> "Please enter City or Tier first"
                else -> "Please enter Total Liquid Cash first"
            }
            setupDraft.update {
                it.copy(
                    showMissingErrors = true,
                    validationAttempt = it.validationAttempt + 1
                )
            }
            calcInputs.update { it.copy(transientMessage = missingMessage) }
            return
        }

        val dob = draft.birthdate ?: return
        val cash = draft.liquidCashInput.toDoubleOrNull()?.coerceAtLeast(0.0) ?: return

        viewModelScope.launch {
            userPreferencesRepository.setFinBrainBirthdate(dob)
            userPreferencesRepository.setFinBrainLiquidCash(cash)
            if (draft.useManualTier) {
                userPreferencesRepository.setFinBrainManualTier(draft.manualTier)
            } else if (draft.selectedCity != null) {
                val c = draft.selectedCity
                userPreferencesRepository.setFinBrainCitySelection(
                    cityName = c.city,
                    country = c.country,
                    tier = c.tier,
                    isManualTier = false,
                    snapshot = CityCostSnapshot(
                        cityName = c.city,
                        country = c.country,
                        tier = c.tier,
                        costOfLivingIndex = c.costOfLivingIndex,
                        rentIndex = c.rentIndex,
                        source = CityCostSource.BUNDLED,
                        updatedAtEpochMs = System.currentTimeMillis()
                    )
                )
            }
            userPreferencesRepository.setFinBrainEnabled(true)
            FinancialBrainAdvisoryWorker.sync(context, true)
            repository.refreshCityAndFxOnlineIfAllowed()
        }
    }

    private fun sanitizeDecimalInput(value: String): String {
        val filtered = value.filter { it.isDigit() || it == '.' }
        val dot = filtered.indexOf('.')
        return if (dot == -1) filtered else filtered.substring(0, dot + 1) + filtered.substring(dot + 1).replace(".", "")
    }
}
