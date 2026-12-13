package com.pennywiseai.tracker.presentation.settings.backup

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.backup.cloud.googledrive.GoogleDriveOAuthManager
import com.pennywiseai.tracker.backup.model.BackupProfile
import com.pennywiseai.tracker.backup.repository.BackupProfileRepository
import com.pennywiseai.tracker.backup.scheduler.BackupScheduleManager
import com.pennywiseai.tracker.billing.EntitlementGate
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class BackupProfilesUiState(
    val profiles: List<BackupProfile> = emptyList(),
    val isGoogleDriveConnected: Boolean = false,
    val isImapModeActive: Boolean = false,
    val googleDriveEmail: String? = null,
    val customClientId: String? = null,
    val defaultClientId: String = GoogleDriveOAuthManager.DEFAULT_CLIENT_ID,
    val editingProfile: BackupProfile? = null,
    val isEditingNew: Boolean = false,
    val isBusy: Boolean = false,
    val message: String? = null
)

@HiltViewModel
class BackupProfilesViewModel @Inject constructor(
    private val repository: BackupProfileRepository,
    private val scheduleManager: BackupScheduleManager,
    private val googleDriveOAuthManager: GoogleDriveOAuthManager,
    private val entitlementGate: EntitlementGate,
    val appAuthManager: com.pennywiseai.tracker.domain.security.AppAuthManager,
    private val userPreferencesRepository: com.pennywiseai.tracker.data.preferences.UserPreferencesRepository,
    private val emailPreferencesStore: com.pennywiseai.tracker.email.data.EmailPreferencesStore? = null
) : ViewModel() {

    val isProEntitled = entitlementGate.isProEntitled
    val isIncomeHiddenByDefault = userPreferencesRepository.isIncomeHiddenByDefault

    private val _uiState = MutableStateFlow(BackupProfilesUiState())
    val uiState: StateFlow<BackupProfilesUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            repository.profilesFlow.collectLatest { profiles ->
                _uiState.update { it.copy(profiles = profiles) }
            }
        }
        viewModelScope.launch {
            googleDriveOAuthManager.isConnectedFlow.collectLatest { connected ->
                _uiState.update { it.copy(isGoogleDriveConnected = connected) }
            }
        }
        viewModelScope.launch {
            googleDriveOAuthManager.accountEmailFlow.collectLatest { email ->
                _uiState.update { it.copy(googleDriveEmail = email) }
            }
        }
        viewModelScope.launch {
            googleDriveOAuthManager.customClientIdFlow.collectLatest { customId ->
                _uiState.update { it.copy(customClientId = customId) }
            }
        }
        emailPreferencesStore?.let { store ->
            viewModelScope.launch {
                store.connectionModeFlow.collectLatest {
                    _uiState.update {
                        it.copy(isImapModeActive = false)
                    }
                }
            }
        }
    }

    fun openEditor(profile: BackupProfile? = null) {
        val editing = profile ?: BackupProfile(
            name = "Backup Profile ${_uiState.value.profiles.size + 1}"
        )
        _uiState.update {
            it.copy(
                editingProfile = editing,
                isEditingNew = (profile == null)
            )
        }
    }

    fun closeEditor() {
        _uiState.update { it.copy(editingProfile = null, isEditingNew = false) }
    }

    fun saveProfile(profile: BackupProfile) {
        viewModelScope.launch {
            repository.saveProfile(profile)
            if (profile.isEnabled) {
                scheduleManager.scheduleProfile(profile)
            } else {
                scheduleManager.cancelProfile(profile.id)
            }
            closeEditor()
        }
    }

    fun deleteProfile(id: String) {
        viewModelScope.launch {
            scheduleManager.cancelProfile(id)
            repository.deleteProfile(id)
        }
    }

    fun toggleProfile(profile: BackupProfile, enabled: Boolean) {
        viewModelScope.launch {
            val updated = profile.copy(isEnabled = enabled)
            repository.saveProfile(updated)
            if (enabled) {
                scheduleManager.scheduleProfile(updated)
            } else {
                scheduleManager.cancelProfile(profile.id)
            }
        }
    }

    fun runProfileNow(profileId: String) {
        scheduleManager.runProfileNow(profileId)
    }

    fun runAllProfilesNow() {
        val profiles = _uiState.value.profiles
        profiles.forEach { profile ->
            scheduleManager.runProfileNow(profile.id)
        }
    }

    fun connectGoogleDrive(context: Context, clientIdOverride: String? = null) {
        viewModelScope.launch {
            try {
                if (clientIdOverride != null) {
                    googleDriveOAuthManager.setCustomClientId(clientIdOverride)
                }
                val intent = googleDriveOAuthManager.createAuthorizationIntent()
                context.startActivity(intent)
            } catch (e: Exception) {
                _uiState.update { it.copy(message = e.message ?: "Failed to initiate Google sign-in") }
            }
        }
    }

    fun disconnectGoogleDrive() {
        viewModelScope.launch {
            googleDriveOAuthManager.disconnect()
        }
    }

    fun clearMessage() {
        _uiState.update { it.copy(message = null) }
    }
}
