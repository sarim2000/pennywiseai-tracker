package com.pennywiseai.tracker.domain.usecase

import com.pennywiseai.shared.data.bootstrap.DefaultCategoryData
import com.pennywiseai.tracker.backup.repository.BackupProfileRepository
import com.pennywiseai.tracker.backup.scheduler.BackupScheduleManager
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.dao.CategoryDao
import com.pennywiseai.tracker.data.database.dao.ProfileDao
import com.pennywiseai.tracker.data.database.dao.TagDao
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.TagEntity
import com.pennywiseai.tracker.data.preferences.TrackingOnlyAccountsStore
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Permanently wipes ALL user data in the app:
 * - Cancels all scheduled backups
 * - Clears all database tables (transactions, accounts, balances, budgets, loans, rules, etc.)
 * - Re-seeds default system categories, default profiles (Personal, Business), and default tags (NEEDS, WANTS)
 * - Clears tracking-only accounts
 * - Clears all backup profiles
 * - Clears user data preferences (safe-to-spend exclusions, main account key, backup passphrase, Google Drive tokens, etc.)
 *
 * Leaves the app completely empty with 0 data anywhere.
 */
@Singleton
open class DeleteAllDataUseCase @Inject constructor(
    private val database: PennyWiseDatabase,
    private val categoryDao: CategoryDao,
    private val profileDao: ProfileDao,
    private val tagDao: TagDao,
    private val trackingOnlyAccountsStore: TrackingOnlyAccountsStore,
    private val backupProfileRepository: BackupProfileRepository,
    private val backupScheduleManager: BackupScheduleManager,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val googleDriveOAuthManager: com.pennywiseai.tracker.backup.cloud.googledrive.GoogleDriveOAuthManager,
    private val accountConnectionCoordinator: com.pennywiseai.tracker.email.data.AccountConnectionCoordinator,
    private val emailConflictStore: com.pennywiseai.tracker.email.conflict.EmailConflictStore
) {
    sealed interface Result {
        data object Success : Result
        data class Error(val message: String) : Result
    }

    open suspend operator fun invoke(): Result {
        return try {
            backupScheduleManager.cancelAll()
            database.clearAllTables()

            // Re-seed default categories
            val defaultCategories = DefaultCategoryData.ALL.mapIndexed { index, seed ->
                CategoryEntity(
                    name = seed.name,
                    color = seed.colorHex,
                    isSystem = true,
                    systemName = seed.name,
                    isIncome = seed.isIncome,
                    isInvestment = seed.isInvestment,
                    displayOrder = index + 1
                )
            }
            categoryDao.insertCategories(defaultCategories)

            // Re-seed default profiles
            profileDao.insert(ProfileEntity(id = 1, name = "Personal", colorHex = "#4CAF50", sortOrder = 0))
            profileDao.insert(ProfileEntity(id = 2, name = "Business", colorHex = "#2196F3", sortOrder = 1))

            // Re-seed default tags
            tagDao.insertTag(TagEntity(name = "NEEDS"))
            tagDao.insertTag(TagEntity(name = "WANTS"))

            // Clear tracking-only accounts
            trackingOnlyAccountsStore.replaceAll(emptySet())

            // Clear backup profiles
            backupProfileRepository.clearAllProfiles()

            // Disconnect Google Drive & Email Sync credentials
            googleDriveOAuthManager.disconnect()
            accountConnectionCoordinator.disconnectAll()
            emailConflictStore.clearAll()

            // Clear user preferences
            userPreferencesRepository.clearUserData()

            Result.Success
        } catch (e: Exception) {
            Result.Error(e.message ?: "Failed to wipe data")
        }
    }
}

/**
 * Backward-compatibility wrapper for DeleteAllDataUseCase.
 */
@Singleton
open class DeleteAllTransactionsUseCase @Inject constructor(
    private val deleteAllDataUseCase: DeleteAllDataUseCase
) {
    sealed interface Result {
        data class Deleted(val deleted: Int) : Result
        data class CountChanged(val expected: Int, val actual: Int) : Result
    }

    open suspend operator fun invoke(expectedCount: Int = 0): Result {
        deleteAllDataUseCase()
        return Result.Deleted(expectedCount)
    }
}
