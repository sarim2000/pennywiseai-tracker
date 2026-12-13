package com.pennywiseai.tracker.data.demo

import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DemoModeManager @Inject constructor(
    private val userPreferencesRepository: UserPreferencesRepository,
    private val demoDataStore: DemoDataStore
) {
    private val scope = CoroutineScope(Dispatchers.Default)

    val isDemoModeActive: StateFlow<Boolean> = userPreferencesRepository.isDemoModeEnabled
        .stateIn(scope, SharingStarted.Eagerly, false)

    val isDemoActive: Boolean
        get() = isDemoModeActive.value

    init {
        scope.launch {
            kotlinx.coroutines.flow.combine(
                userPreferencesRepository.isDemoModeEnabled,
                userPreferencesRepository.baseCurrency
            ) { isEnabled, currency ->
                isEnabled to currency
            }.collect { (isEnabled, currency) ->
                if (isEnabled) {
                    demoDataStore.initDemoData(currency)
                }
            }
        }
    }

    suspend fun enableDemoMode() {
        val currency = userPreferencesRepository.baseCurrency.first()
        demoDataStore.initDemoData(currency)
        userPreferencesRepository.setDemoModeEnabled(true)
    }

    suspend fun disableDemoMode() {
        userPreferencesRepository.setDemoModeEnabled(false)
    }
}
