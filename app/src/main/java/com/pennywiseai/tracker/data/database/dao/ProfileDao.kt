package com.pennywiseai.tracker.data.database.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Update
import com.pennywiseai.core.dates.LocalDateTime
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ProfileDao {

    @Query("SELECT * FROM profiles ORDER BY sort_order ASC")
    fun observeAllProfiles(): Flow<List<ProfileEntity>>

    @Query("SELECT * FROM profiles ORDER BY sort_order ASC")
    suspend fun getAllProfiles(): List<ProfileEntity>

    @Query("SELECT * FROM profiles WHERE id = :id")
    suspend fun getById(id: Long): ProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(profile: ProfileEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(profiles: List<ProfileEntity>)

    @Update
    suspend fun update(profile: ProfileEntity)

    /**
     * The highest id a profile has or a budget still names: a budget keeps a deleted profile's id
     * to say its profile is gone, so a new profile must not take it.
     */
    @Query("SELECT MAX(COALESCE((SELECT MAX(id) FROM profiles), 0), COALESCE((SELECT MAX(scope_profile_id) FROM budgets), 0))")
    suspend fun highestUsedId(): Long

    /** Rows set to the profile outright follow their account again. Deleted rows too: they can be restored. */
    @Query("UPDATE transactions SET profile_id = NULL, updated_at = :now WHERE profile_id = :id")
    suspend fun releaseTransactions(id: Long, now: LocalDateTime)

    @Query("UPDATE account_balances SET profile_id = 1 WHERE profile_id = :id")
    suspend fun releaseAccounts(id: Long)

    @Query("UPDATE recurring_transactions SET profile_id = 1 WHERE profile_id = :id")
    suspend fun releaseRecurring(id: Long)

    /** Its goals are listed in every profile. */
    @Query("UPDATE goals SET profile_id = NULL WHERE profile_id = :id")
    suspend fun releaseGoals(id: Long)

    @Query("SELECT COUNT(*) FROM budgets WHERE scope_profile_id = :id")
    suspend fun countBudgets(id: Long): Int

    @Query("DELETE FROM profiles WHERE id = :id AND id NOT IN (1, 2)")
    suspend fun deleteById(id: Long): Int
}
