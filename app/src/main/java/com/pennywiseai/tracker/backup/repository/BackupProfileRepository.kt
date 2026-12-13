package com.pennywiseai.tracker.backup.repository

import com.pennywiseai.tracker.backup.model.BackupDestination
import com.pennywiseai.tracker.backup.model.BackupFormat
import com.pennywiseai.tracker.backup.model.BackupProfile
import com.pennywiseai.tracker.backup.model.RunStatus
import com.pennywiseai.tracker.backup.model.ScheduleConfig
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class BackupProfileRepository @Inject constructor(
    private val userPreferencesRepository: UserPreferencesRepository
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val mutex = Mutex()

    val profilesFlow: Flow<List<BackupProfile>> = userPreferencesRepository.backupProfilesJson.map { rawJson ->
        if (rawJson.isNullOrBlank()) {
            getOrMigrateLegacyProfiles()
        } else {
            try {
                json.decodeFromString<List<BackupProfile>>(rawJson)
            } catch (e: Exception) {
                emptyList()
            }
        }
    }

    suspend fun getAllProfiles(): List<BackupProfile> = profilesFlow.first()

    suspend fun getProfileById(id: String): BackupProfile? =
        getAllProfiles().find { it.id == id }

    suspend fun saveProfile(profile: BackupProfile) = mutex.withLock {
        val current = getAllProfiles().toMutableList()
        val index = current.indexOfFirst { it.id == profile.id }
        if (index >= 0) {
            current[index] = profile
        } else {
            current.add(profile)
        }
        persistProfiles(current)
    }

    suspend fun deleteProfile(id: String) = mutex.withLock {
        val current = getAllProfiles().toMutableList()
        if (current.removeAll { it.id == id }) {
            persistProfiles(current)
        }
    }

    suspend fun updateRunStatus(
        id: String,
        status: RunStatus,
        timestamp: Long? = null,
        errorMessage: String? = null
    ) = mutex.withLock {
        val current = getAllProfiles().toMutableList()
        val index = current.indexOfFirst { it.id == id }
        if (index >= 0) {
            val existing = current[index]
            current[index] = existing.copy(
                lastRunStatus = status,
                lastRunTimestamp = timestamp ?: existing.lastRunTimestamp,
                lastErrorMessage = if (status == RunStatus.SUCCESS) null else (errorMessage ?: existing.lastErrorMessage)
            )
            persistProfiles(current)
        }
    }

    suspend fun clearAllProfiles() = mutex.withLock {
        persistProfiles(emptyList())
    }

    private suspend fun persistProfiles(profiles: List<BackupProfile>) {
        val encoded = json.encodeToString(profiles)
        userPreferencesRepository.setBackupProfilesJson(encoded)
    }

    private suspend fun getOrMigrateLegacyProfiles(): List<BackupProfile> {
        val legacyEnabled = userPreferencesRepository.isScheduledFolderBackupEnabled()
        val legacyUri = userPreferencesRepository.getScheduledFolderBackupTreeUri()
        val legacyTimestamp = userPreferencesRepository.scheduledFolderBackupLastTimestamp.first()
        val legacyReceipts = userPreferencesRepository.folderBackupIncludeReceipts.first()

        if (!legacyUri.isNullOrBlank() || legacyEnabled) {
            val migratedProfile = BackupProfile(
                name = "Local Folder Backup",
                isEnabled = legacyEnabled,
                scheduleConfig = ScheduleConfig.Daily(hour = 2, minute = 0),
                destination = BackupDestination.LocalFolder(treeUri = legacyUri ?: ""),
                format = BackupFormat.PENNYWISE_JSON,
                includeReceipts = legacyReceipts,
                lastRunTimestamp = legacyTimestamp,
                lastRunStatus = if (legacyTimestamp != null) RunStatus.SUCCESS else RunStatus.IDLE
            )
            val list = listOf(migratedProfile)
            persistProfiles(list)
            return list
        }
        return emptyList()
    }
}
