package com.pennywiseai.tracker.data.database.dao

import androidx.room3.*
import com.pennywiseai.core.dates.LocalDateTime
import com.pennywiseai.core.dates.currentDateTime
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity
import com.pennywiseai.tracker.data.database.entity.TripExclusionEntity
import com.pennywiseai.tracker.data.database.rules.TripOverlapException
import com.pennywiseai.tracker.data.database.rules.resolveTripSave
import com.pennywiseai.tracker.data.database.rules.tripExclusionFor
import kotlinx.coroutines.flow.Flow

@Dao
interface TransactionGroupDao {

    @Insert
    suspend fun insertGroup(group: TransactionGroupEntity): Long

    @Update
    suspend fun updateGroup(group: TransactionGroupEntity)

    @Delete
    suspend fun deleteGroup(group: TransactionGroupEntity)

    @Transaction
    suspend fun unlinkAndDeleteGroup(group: TransactionGroupEntity) {
        unlinkAllTransactions(group.id)
        deleteGroup(group)
    }

    @Transaction
    suspend fun createGroupAndLink(group: TransactionGroupEntity, transactionId: Long): Long {
        val groupId = insertGroup(group)
        // Same path as any move, so a row leaving a trip for this new group is excluded from it.
        addToGroup(transactionId, groupId)
        return groupId
    }

    @Query("SELECT * FROM transaction_groups WHERE id = :id")
    suspend fun getGroupById(id: Long): TransactionGroupEntity?

    @Query("SELECT * FROM transaction_groups ORDER BY updated_at DESC")
    fun getAllGroups(): Flow<List<TransactionGroupEntity>>

    @Query("SELECT * FROM transactions WHERE group_id = :groupId AND is_deleted = 0 ORDER BY date_time DESC")
    fun getTransactionsForGroup(groupId: Long): Flow<List<TransactionEntity>>

    /** Every grouped transaction in one query — for building all group summaries at once. */
    @Query("SELECT * FROM transactions WHERE group_id IS NOT NULL AND is_deleted = 0")
    fun getAllGroupedTransactions(): Flow<List<TransactionEntity>>

    @Query("UPDATE transactions SET group_id = :groupId, updated_at = strftime('%Y-%m-%dT%H:%M:%f', 'now', 'localtime') WHERE id = :transactionId")
    suspend fun linkTransaction(transactionId: Long, groupId: Long)

    @Query("UPDATE transactions SET group_id = NULL, updated_at = strftime('%Y-%m-%dT%H:%M:%f', 'now', 'localtime') WHERE id = :transactionId")
    suspend fun unlinkTransaction(transactionId: Long)

    @Query("UPDATE transactions SET group_id = NULL, updated_at = strftime('%Y-%m-%dT%H:%M:%f', 'now', 'localtime') WHERE group_id = :groupId")
    suspend fun unlinkAllTransactions(groupId: Long)

    /** The latest ungrouped rows in the [profileId] profile (null for all); filtered before the limit. */
    @Query("""
        SELECT * FROM transactions t
        WHERE t.group_id IS NULL AND t.is_deleted = 0 AND $IN_PROFILE_SQL
        ORDER BY t.date_time DESC
        LIMIT :limit
    """)
    fun getRecentUngroupedTransactions(profileId: Long?, limit: Int = 50): Flow<List<TransactionEntity>>

    @Query("""
        SELECT * FROM transactions
        WHERE group_id IS NULL AND is_deleted = 0
        AND (merchant_name LIKE '%' || :query || '%' OR category LIKE '%' || :query || '%' OR description LIKE '%' || :query || '%')
        ORDER BY date_time DESC
        LIMIT :limit
    """)
    fun searchUngroupedTransactions(query: String, limit: Int = 50): Flow<List<TransactionEntity>>

    /** The overlap check and the write in one transaction, so two quick saves can't both pass (#1463). */
    @Transaction
    suspend fun insertGroupChecked(group: TransactionGroupEntity): Long {
        val toSave = if (group.tripStart == null) group else resolveAgainstTrips(group)
        return insertGroup(toSave)
    }

    /** Checks only when the window changed, so renaming a trip that already overlaps stays possible. */
    @Transaction
    suspend fun updateGroupChecked(group: TransactionGroupEntity) {
        val stored = getGroupById(group.id)
        val changed = stored == null || stored.tripStart != group.tripStart || stored.tripEnd != group.tripEnd
        updateGroup(if (group.tripStart != null && changed) resolveAgainstTrips(group) else group)
    }

    // Starts the trip after trips already ended today if that clears every conflict; else refuses.
    private suspend fun resolveAgainstTrips(group: TransactionGroupEntity): TransactionGroupEntity {
        val trips = getAllTrips()
        val saved = resolveTripSave(group, trips, currentDateTime())
        saved.blocker?.let { throw TripOverlapException(it.name) }
        return saved.trip
    }

    @Query("SELECT * FROM transaction_groups WHERE trip_start IS NOT NULL")
    suspend fun getAllTrips(): List<TransactionGroupEntity>

    /** Ends the trip at [now] only if it is running at [now]; returns the rows changed (0 = nothing to stop). */
    @Query("""
        UPDATE transaction_groups SET trip_end = :now, updated_at = :now
        WHERE id = :groupId AND trip_start IS NOT NULL AND trip_start <= :now AND (trip_end IS NULL OR trip_end >= :now)
    """)
    suspend fun stopTripIfRunning(groupId: Long, now: LocalDateTime): Int

    /** Bumps only the modified time, so it can't overwrite a concurrent stop or rename. */
    @Query("UPDATE transaction_groups SET updated_at = :now WHERE id = :groupId")
    suspend fun touchGroup(groupId: Long, now: LocalDateTime)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTripExclusion(exclusion: TripExclusionEntity)

    @Query("DELETE FROM trip_exclusions WHERE group_id = :groupId AND transaction_hash = :hash")
    suspend fun deleteTripExclusion(groupId: Long, hash: String)

    @Query("SELECT * FROM trip_exclusions")
    suspend fun getAllTripExclusions(): List<TripExclusionEntity>

    @Query("SELECT * FROM transactions WHERE id = :transactionId")
    suspend fun getTransactionById(transactionId: Long): TransactionEntity?

    /** Takes a row out of its group; from a trip it is also remembered by hash so a rebuild can't re-add it (#1463). */
    @Transaction
    suspend fun removeFromGroup(transactionId: Long) {
        val tx = getTransactionById(transactionId)
        val group = tx?.groupId?.let { getGroupById(it) }
        tx?.let { tripExclusionFor(it, group) }?.let { insertTripExclusion(it) }
        unlinkTransaction(transactionId)
    }

    /**
     * [removeFromGroup], but only if the row is still in [expectedGroupId], read inside the same
     * transaction: a row that moved meanwhile is left alone and nothing is excluded. False then.
     */
    @Transaction
    suspend fun removeFromGroupIfIn(transactionId: Long, expectedGroupId: Long): Boolean {
        if (getTransactionById(transactionId)?.groupId != expectedGroupId) return false
        removeFromGroup(transactionId)
        return true
    }

    /** Putting a row back by hand clears its exclusion (#1463). */
    @Transaction
    suspend fun addToGroup(transactionId: Long, groupId: Long) {
        val tx = getTransactionById(transactionId)
        // Moving a row out of a trip into another group leaves that trip like a removal does.
        val from = tx?.groupId?.takeIf { it != groupId }
        if (tx != null && from != null) tripExclusionFor(tx, getGroupById(from))?.let { insertTripExclusion(it) }
        tx?.transactionHash?.let { deleteTripExclusion(groupId, it) }
        linkTransaction(transactionId, groupId)
    }

    /**
     * Ungrouped spending (expense or card spend, not recurring, no loan, not deleted) dated inside
     * [start]..[end] (open end = no upper bound) that the trip hasn't had removed by hash. Bounded
     * by the window and [limit], newest first, so a long ledger is never loaded whole.
     */
    @Query("""
        SELECT * FROM transactions
        WHERE group_id IS NULL AND loan_id IS NULL AND is_recurring = 0 AND is_deleted = 0
        AND transaction_type IN ('EXPENSE', 'CREDIT')
        AND date_time >= :start AND (:end IS NULL OR date_time <= :end)
        AND transaction_hash NOT IN (SELECT transaction_hash FROM trip_exclusions WHERE group_id = :groupId)
        ORDER BY date_time DESC
        LIMIT :limit
    """)
    suspend fun getTripBackfillCandidates(
        groupId: Long,
        start: LocalDateTime,
        end: LocalDateTime?,
        limit: Int
    ): List<TransactionEntity>

    /** All of [transactionIds] into [groupId] in one transaction; a row grouped meanwhile is left where it is. */
    @Transaction
    suspend fun addAllToGroup(transactionIds: List<Long>, groupId: Long, now: LocalDateTime) {
        transactionIds.forEach { id ->
            val tx = getTransactionById(id)
            if (tx != null && tx.groupId == null) addToGroup(id, groupId)
        }
        touchGroup(groupId, now)
    }

    /** Of [ids], the rows still in [groupId] that can become reimbursable: live spending with no reimbursement state. */
    @Query("""
        SELECT id FROM transactions
        WHERE group_id = :groupId AND id IN (:ids) AND is_deleted = 0
        AND reimbursement_status IS NULL AND transaction_type IN ('EXPENSE', 'CREDIT')
    """)
    suspend fun getMarkableForReimbursement(groupId: Long, ids: List<Long>): List<Long>

    /** The same two columns as [TransactionDao.setReimbursement] with PENDING and no link. */
    @Query("UPDATE transactions SET reimbursement_status = 'PENDING', reimbursed_by_id = NULL, updated_at = :now WHERE id IN (:ids) AND reimbursement_status IS NULL")
    suspend fun markReimbursablePending(ids: List<Long>, now: LocalDateTime): Int

    /** Undo of [markGroupReimbursable]: only rows still merely pending go back to not reimbursable. */
    @Query("UPDATE transactions SET reimbursement_status = NULL, reimbursed_by_id = NULL, updated_at = :now WHERE id IN (:ids) AND reimbursement_status = 'PENDING'")
    suspend fun clearReimbursablePending(ids: List<Long>, now: LocalDateTime): Int

    /**
     * Marks the [candidateIds] that still qualify as reimbursable, in one transaction, and returns
     * the ids it really changed (what an Undo restores). Chunked under SQLite's old 999-variable cap.
     */
    @Transaction
    suspend fun markGroupReimbursable(groupId: Long, candidateIds: List<Long>, now: LocalDateTime): List<Long> =
        candidateIds.chunked(IN_CHUNK).flatMap { chunk ->
            getMarkableForReimbursement(groupId, chunk).also { if (it.isNotEmpty()) markReimbursablePending(it, now) }
        }

    @Transaction
    suspend fun undoGroupReimbursable(ids: List<Long>, now: LocalDateTime) {
        ids.chunked(IN_CHUNK).forEach { clearReimbursablePending(it, now) }
    }

    // Used by BackupImporter.replaceAllData to clear groups before re-import.
    @Query("DELETE FROM transaction_groups")
    suspend fun deleteAllGroups()
}

// Room's `IN (:ids)` is one SQLite variable per id, capped at 999 before Android 11.
private const val IN_CHUNK = 500
