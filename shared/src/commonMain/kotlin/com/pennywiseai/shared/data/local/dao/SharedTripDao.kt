package com.pennywiseai.shared.data.local.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import com.pennywiseai.shared.data.local.entity.SharedTripEntity
import com.pennywiseai.shared.data.local.entity.SharedTripMemberEntity
import com.pennywiseai.shared.domain.trips.InvalidTripException
import com.pennywiseai.shared.domain.trips.Trips

private const val TRIP_GONE = "This trip was deleted."

/**
 * Trips and which transactions are in them ([Trips]). Each write is one transaction. Nothing here
 * changes a transaction, how it counts, or any balance. Only live rows are in a trip: a deleted
 * row's link is removed by the delete itself ([SharedLedgerDao.softDelete]), and the reads here
 * skip deleted rows as well.
 */
@Dao
abstract class SharedTripDao {
    /** Newest first: by first day where there is one, else by when it was made. */
    @Query("SELECT * FROM shared_transaction_groups ORDER BY COALESCE(start_epoch_millis, created_at_epoch_millis) DESC, id DESC")
    abstract suspend fun trips(): List<SharedTripEntity>

    @Query("SELECT * FROM shared_transaction_groups WHERE id = :id")
    abstract suspend fun trip(id: Long): SharedTripEntity?

    /** Every live row in a trip, with its trip. */
    @Query(
        """
        SELECT m.* FROM shared_transaction_group_members m
        INNER JOIN shared_transactions t ON t.id = m.transaction_id AND t.is_deleted = 0
    """
    )
    abstract suspend fun members(): List<SharedTripMemberEntity>

    /** The trip the live row [transactionId] is in, if any. */
    @Query(
        """
        SELECT g.* FROM shared_transaction_groups g
        INNER JOIN shared_transaction_group_members m ON m.group_id = g.id
        INNER JOIN shared_transactions t ON t.id = m.transaction_id AND t.is_deleted = 0
        WHERE m.transaction_id = :transactionId
    """
    )
    abstract suspend fun tripOf(transactionId: Long): SharedTripEntity?

    /** A new trip's id. A [SharedTripEntity.uid] saved before is not saved again: its trip's id comes back. */
    @Transaction
    internal open suspend fun create(trip: SharedTripEntity): Long {
        tripByUid(trip.uid)?.let { return it.id }
        Trips.tripProblem(trip.name, trip.startEpochMillis, trip.endEpochMillis)?.let { throw InvalidTripException(it) }
        return insertTrip(trip.copy(id = 0L, name = trip.name.trim(), note = trip.note?.trim()?.takeIf { it.isNotEmpty() }))
    }

    /** Rewrites the trip's own fields. Which rows are in it stays as it is, whatever its dates now say. */
    @Transaction
    internal open suspend fun update(id: Long, name: String, note: String?, startEpochMillis: Long?, endEpochMillis: Long?, now: Long) {
        val trip = trip(id) ?: throw InvalidTripException(TRIP_GONE)
        Trips.tripProblem(name, startEpochMillis, endEpochMillis)?.let { throw InvalidTripException(it) }
        updateTrip(id, name.trim(), note?.trim()?.takeIf { it.isNotEmpty() }, startEpochMillis, endEpochMillis, maxOf(now, trip.updatedAtEpochMillis))
    }

    /** Deletes the trip. Its transactions stay as they are, in no trip. Deleting it again changes nothing. */
    @Transaction
    internal open suspend fun delete(id: Long) {
        // Not left to the cascade.
        deleteMembersOf(id)
        deleteTrip(id)
    }

    /**
     * Puts the live row [transactionId] in trip [tripId], moving it out of any other, or out of
     * every trip when [tripId] is null. Putting it where it already is changes nothing.
     */
    @Transaction
    internal open suspend fun setTrip(transactionId: Long, tripId: Long?) {
        val type = liveType(transactionId) ?: throw TransactionGoneException()
        if (tripId == null) {
            deleteMemberOf(transactionId)
            return
        }
        if (trip(tripId) == null) throw InvalidTripException(TRIP_GONE)
        if (!Trips.canJoin(type)) throw InvalidTripException("A transfer between your accounts isn't spending, so it can't be in a trip.")
        upsertMember(SharedTripMemberEntity(transactionId = transactionId, groupId = tripId))
    }

    /**
     * Adds the rows [transactionIds] to trip [tripId] at once. A row that is deleted, a transfer,
     * or already in a trip (this one or another) is left as it is, so adding the same rows again
     * changes nothing and a row in another trip is never taken from it. How many were added.
     */
    @Transaction
    internal open suspend fun addAll(tripId: Long, transactionIds: List<Long>): Int {
        if (trip(tripId) == null) throw InvalidTripException(TRIP_GONE)
        var added = 0
        transactionIds.distinct().forEach { id ->
            val type = liveType(id) ?: return@forEach
            if (!Trips.canJoin(type)) return@forEach
            if (insertMemberIfFree(SharedTripMemberEntity(transactionId = id, groupId = tripId)) != -1L) added++
        }
        return added
    }

    /**
     * Marks the trip's rows that can be reimbursable expenses as waiting to be paid back, in one
     * statement: live money out (EXPENSE or CREDIT) with no status yet. Transfers, income and rows
     * already pending or paid back are left as they are, so doing it again changes nothing. No
     * income is added and nothing else on a row changes. How many it marked.
     */
    @Query(
        """
        UPDATE shared_transactions
        SET reimbursement_status = 'PENDING', updated_at_epoch_millis = :now
        WHERE id IN (SELECT transaction_id FROM shared_transaction_group_members WHERE group_id = :tripId)
          AND is_deleted = 0 AND reimbursement_status IS NULL
          AND transaction_type IN ('EXPENSE', 'CREDIT') AND transfer_pair_id IS NULL
    """
    )
    abstract suspend fun markReimbursable(tripId: Long, now: Long): Int

    @Query("SELECT transaction_type FROM shared_transactions WHERE id = :id AND is_deleted = 0")
    protected abstract suspend fun liveType(id: Long): String?

    @Query("SELECT * FROM shared_transaction_groups WHERE uid = :uid")
    protected abstract suspend fun tripByUid(uid: String): SharedTripEntity?

    @Insert
    protected abstract suspend fun insertTrip(row: SharedTripEntity): Long

    @Query(
        """
        UPDATE shared_transaction_groups
        SET name = :name, note = :note, start_epoch_millis = :startEpochMillis, end_epoch_millis = :endEpochMillis,
            updated_at_epoch_millis = :now
        WHERE id = :id
    """
    )
    protected abstract suspend fun updateTrip(id: Long, name: String, note: String?, startEpochMillis: Long?, endEpochMillis: Long?, now: Long)

    @Query("DELETE FROM shared_transaction_groups WHERE id = :id")
    protected abstract suspend fun deleteTrip(id: Long)

    @Query("DELETE FROM shared_transaction_group_members WHERE group_id = :tripId")
    protected abstract suspend fun deleteMembersOf(tripId: Long)

    @Query("DELETE FROM shared_transaction_group_members WHERE transaction_id = :transactionId")
    protected abstract suspend fun deleteMemberOf(transactionId: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun upsertMember(row: SharedTripMemberEntity)

    /** -1 when the row is in a trip already. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertMemberIfFree(row: SharedTripMemberEntity): Long
}
