package com.pennywiseai.tracker.data.database.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import com.pennywiseai.tracker.data.database.entity.TransactionLocationEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TransactionLocationDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLocation(location: TransactionLocationEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLocations(locations: List<TransactionLocationEntity>): List<Long>

    @Query("SELECT * FROM transaction_locations WHERE transaction_id = :transactionId LIMIT 1")
    fun getLocationForTransaction(transactionId: Long): Flow<TransactionLocationEntity?>

    @Query("SELECT * FROM transaction_locations WHERE transaction_id = :transactionId LIMIT 1")
    suspend fun getLocationForTransactionSync(transactionId: Long): TransactionLocationEntity?

    @Query("DELETE FROM transaction_locations WHERE transaction_id = :transactionId")
    suspend fun deleteLocationForTransaction(transactionId: Long)

    @Query("DELETE FROM transaction_locations")
    suspend fun deleteAllLocations()

    @Query("SELECT * FROM transaction_locations")
    fun getAllLocations(): Flow<List<TransactionLocationEntity>>

    @Query("SELECT * FROM transaction_locations")
    suspend fun getAllLocationsSync(): List<TransactionLocationEntity>
}
