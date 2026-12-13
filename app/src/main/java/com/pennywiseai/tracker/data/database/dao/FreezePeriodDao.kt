package com.pennywiseai.tracker.data.database.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Update
import com.pennywiseai.tracker.data.database.entity.FreezePeriodEntity
import java.time.LocalDateTime
import kotlinx.coroutines.flow.Flow

@Dao
interface FreezePeriodDao {

    @Query("SELECT * FROM freeze_periods ORDER BY start_date_time DESC, id DESC")
    fun observeAll(): Flow<List<FreezePeriodEntity>>

    @Query("SELECT * FROM freeze_periods ORDER BY start_date_time DESC, id DESC")
    suspend fun getAllSync(): List<FreezePeriodEntity>

    @Query("SELECT * FROM freeze_periods WHERE is_enabled = 1 ORDER BY start_date_time DESC, id DESC")
    suspend fun getEnabledSync(): List<FreezePeriodEntity>

    @Query("SELECT * FROM freeze_periods WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): FreezePeriodEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(period: FreezePeriodEntity): Long

    @Update
    suspend fun update(period: FreezePeriodEntity)

    @Query("DELETE FROM freeze_periods WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM freeze_periods")
    suspend fun deleteAll()

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM freeze_periods
            WHERE is_enabled = 1
              AND datetime(:dateTime) BETWEEN datetime(start_date_time) AND datetime(end_date_time)
        )
        """
    )
    suspend fun isTimestampFrozen(dateTime: LocalDateTime): Boolean
}
