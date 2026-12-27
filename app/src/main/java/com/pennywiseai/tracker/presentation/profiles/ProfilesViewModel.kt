package com.pennywiseai.tracker.presentation.profiles

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.billing.EntitlementGate
import com.pennywiseai.tracker.core.TransactionWidgets
import com.pennywiseai.tracker.core.entitlement.FreeTierLimits
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.ProfileRepository
import com.pennywiseai.tracker.ui.components.PRESET_COLORS
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class ProfilesViewModel @Inject constructor(
    profileRepository: ProfileRepository,
    accountBalanceRepository: AccountBalanceRepository,
    private val entitlementGate: EntitlementGate,
) : ViewModel() {
    /** Each profile with how many accounts it has; null while loading. */
    val profiles: StateFlow<List<Pair<ProfileEntity, Int>>?> = combine(
        profileRepository.observeAllProfiles(),
        accountBalanceRepository.getAllLatestBalances(),
    ) { profiles, accounts -> profiles.map { profile -> profile to accounts.count { it.profileId == profile.id } } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The free limit stops a new profile only; the ones already here always work. */
    fun canAdd(): Boolean = entitlementGate.isProEntitled.value || (profiles.value?.size ?: 0) < FreeTierLimits.MAX_PROFILES
}

/** Tried in order for a new profile: well apart from each other, Personal's green and Business's blue. */
private val NEW_PROFILE_COLORS = listOf("#FB8C00", "#D81B60", "#8E24AA", "#6D4C41", "#00897B")

/** An account by its bank and last 4. */
typealias AccountId = Pair<String, String>

val AccountBalanceEntity.accountId: AccountId get() = bankName to accountLast4

data class ProfileForm(val name: String = "", val color: String = "", val accounts: Set<AccountId> = emptySet())

enum class ProfileNameError { BLANK, TAKEN }

data class ProfileEditUiState(
    val isLoading: Boolean = true,
    /** The stored profile when editing; null when adding. */
    val original: ProfileEntity? = null,
    val form: ProfileForm = ProfileForm(),
    val openedForm: ProfileForm = ProfileForm(),
    val profiles: List<ProfileEntity> = emptyList(),
    val accounts: List<AccountBalanceEntity> = emptyList(),
    /** Budgets that count only this profile. */
    val budgets: Int = 0,
    /** Errors only show after the first save attempt. */
    val showErrors: Boolean = false,
    /** Rows of the moved accounts that are set to another profile: ask whether they move too. */
    val rowsSetElsewhere: Int = 0,
    val isSaving: Boolean = false,
    val saveFailed: Boolean = false,
    val done: Boolean = false,
) {
    val isPersonal: Boolean get() = original?.id == ProfileEntity.PERSONAL_ID
    val canDelete: Boolean get() = original != null && !isPersonal && original.id != ProfileEntity.BUSINESS_ID
    val hasUnsavedChanges: Boolean get() = !done && form != openedForm
    val nameError: ProfileNameError?
        get() = when {
            form.name.isBlank() -> ProfileNameError.BLANK
            // A backup knows an added profile by its name, so two can't share one. A merge can still
            // leave two alike: those stay editable until renamed.
            form.name != openedForm.name && profiles.any { it.id != original?.id && it.name.trim().equals(form.name.trim(), ignoreCase = true) } -> ProfileNameError.TAKEN
            else -> null
        }
}

@HiltViewModel
class ProfileEditViewModel @Inject constructor(
    private val profileRepository: ProfileRepository,
    private val accountBalanceRepository: AccountBalanceRepository,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val transactionWidgets: TransactionWidgets,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    private val profileId: Long = savedStateHandle.get<Long>("profileId") ?: -1L

    private val _uiState = MutableStateFlow(ProfileEditUiState())
    val uiState: StateFlow<ProfileEditUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            val profiles = profileRepository.getAllProfiles()
            val accounts = accountBalanceRepository.getAllLatestBalancesOnce()
            val original = profiles.firstOrNull { it.id == profileId }
            val form = ProfileForm(
                name = original?.name.orEmpty(),
                color = original?.colorHex ?: ((NEW_PROFILE_COLORS + PRESET_COLORS).firstOrNull { c -> profiles.none { it.colorHex == c } } ?: PRESET_COLORS.first()),
                accounts = accounts.filter { it.profileId == original?.id }.map { it.accountId }.toSet(),
            )
            _uiState.value = ProfileEditUiState(
                isLoading = false,
                original = original,
                form = form,
                openedForm = form,
                profiles = profiles,
                accounts = accounts,
                budgets = original?.let { profileRepository.countBudgets(it.id) } ?: 0,
            )
        }
    }

    fun update(transform: (ProfileForm) -> ProfileForm) = _uiState.update { it.copy(form = transform(it.form), saveFailed = false) }

    fun toggleAccount(account: AccountId) =
        update { it.copy(accounts = if (account in it.accounts) it.accounts - account else it.accounts + account) }

    /** Saves, unless rows of the moved accounts are set to another profile: then asks first ([moveRows] null). */
    fun save(moveRows: Boolean? = null) {
        val state = _uiState.value
        if (state.isSaving || state.isLoading) return
        if (state.nameError != null) {
            _uiState.update { it.copy(showErrors = true) }
            return
        }
        val into = (state.form.accounts - state.openedForm.accounts).toList()
        val outOf = (state.openedForm.accounts - state.form.accounts).toList()
        _uiState.update { it.copy(isSaving = true, rowsSetElsewhere = 0) }
        viewModelScope.launch {
            val result = runCatching {
                val elsewhere = if (moveRows == null) profileRepository.countRowsSetElsewhere(state.original?.id, into, outOf) else 0
                if (elsewhere == 0) {
                    profileRepository.save(state.original, state.form.name.trim(), state.form.color, into, outOf, moveRows == true)
                    transactionWidgets.refresh()
                }
                elsewhere
            }
            _uiState.update {
                it.copy(isSaving = false, saveFailed = result.isFailure, rowsSetElsewhere = result.getOrDefault(0), done = result.getOrNull() == 0)
            }
        }
    }

    fun dismissMoveRows() = _uiState.update { it.copy(rowsSetElsewhere = 0) }

    fun delete() {
        val id = _uiState.value.original?.id ?: return
        if (_uiState.value.isSaving) return
        _uiState.update { it.copy(isSaving = true) }
        viewModelScope.launch {
            val result = runCatching {
                // Leaving the screen can't stop it halfway, with Home still on a profile that is gone.
                withContext(NonCancellable) {
                    profileRepository.delete(id)
                    userPreferencesRepository.forgetMissingProfiles(profileRepository.getAllProfiles().map { it.id }.toSet())
                    transactionWidgets.refresh()
                }
            }
            _uiState.update { it.copy(isSaving = false, saveFailed = result.isFailure, done = result.isSuccess) }
        }
    }
}
