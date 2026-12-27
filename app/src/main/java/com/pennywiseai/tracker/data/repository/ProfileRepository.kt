package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.dao.ProfileDao
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.withTransaction
import kotlinx.coroutines.flow.Flow
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ProfileRepository @Inject constructor(
    private val database: PennyWiseDatabase,
    private val profileDao: ProfileDao
) {
    fun observeAllProfiles(): Flow<List<ProfileEntity>> = profileDao.observeAllProfiles()

    suspend fun getAllProfiles(): List<ProfileEntity> = profileDao.getAllProfiles()

    suspend fun getById(id: Long): ProfileEntity? = profileDao.getById(id)

    /**
     * Adds a profile ([original] null) or saves its new name and colour, and moves accounts
     * (bank, last 4) [into] it and [outOf] it, back to Personal. With [moveRows], rows of those
     * accounts that were set to another profile outright move too; without, they keep it.
     */
    suspend fun save(
        original: ProfileEntity?,
        name: String,
        colorHex: String,
        into: List<Pair<String, String>>,
        outOf: List<Pair<String, String>>,
        moveRows: Boolean
    ): Long = database.withTransaction {
        val profile = original?.copy(name = name, colorHex = colorHex) ?: ProfileEntity(
            id = profileDao.highestUsedId() + 1,
            name = name,
            colorHex = colorHex,
            sortOrder = (profileDao.getAllProfiles().maxOfOrNull { it.sortOrder } ?: 0) + 1
        )
        if (original == null) profileDao.insert(profile) else profileDao.update(profile)
        val now = LocalDateTime.now()
        moves(profile.id, into, outOf).forEach { (account, target) ->
            database.accountBalanceDao().setAccountProfile(account.first, account.second, target)
            if (moveRows) database.transactionDao().setProfileForAccountTransactions(account.first, account.second, target, now)
        }
        profile.id
    }

    /** How many rows [save] would leave in another profile without its `moveRows`. [id] null for a new profile. */
    suspend fun countRowsSetElsewhere(id: Long?, into: List<Pair<String, String>>, outOf: List<Pair<String, String>>): Int =
        moves(id ?: -1, into, outOf).sumOf { (account, target) ->
            database.transactionDao().countExplicitProfileMismatchForAccount(account.first, account.second, target)
        }

    private fun moves(id: Long, into: List<Pair<String, String>>, outOf: List<Pair<String, String>>) =
        into.map { it to id } + outOf.map { it to ProfileEntity.PERSONAL_ID }

    /** How many budgets count only this profile's spending. They stop counting anything once it is deleted. */
    suspend fun countBudgets(id: Long): Int = profileDao.countBudgets(id)

    /**
     * Deletes an added profile (never Personal or Business). Its accounts go back to Personal and
     * its transactions follow their accounts; nothing else is deleted.
     */
    suspend fun delete(id: Long) {
        if (id == ProfileEntity.PERSONAL_ID || id == ProfileEntity.BUSINESS_ID) return
        database.withTransaction {
            profileDao.releaseTransactions(id, LocalDateTime.now())
            profileDao.releaseAccounts(id)
            profileDao.releaseRecurring(id)
            profileDao.releaseGoals(id)
            profileDao.deleteById(id)
        }
    }
}
