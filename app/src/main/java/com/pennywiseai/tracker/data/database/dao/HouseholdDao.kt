package com.pennywiseai.tracker.data.database.dao

import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Embedded
import androidx.room3.Insert
import androidx.room3.Query
import androidx.room3.Update
import androidx.room3.Upsert
import com.pennywiseai.tracker.data.database.entity.HouseholdAccount
import com.pennywiseai.tracker.data.database.entity.HouseholdAccountShareEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdCategoryEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEntryEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdInboxEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdMemberEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipLogEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdOutboxEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdOutboxKind
import com.pennywiseai.tracker.data.database.entity.HouseholdPreviewRow
import com.pennywiseai.tracker.data.database.entity.HouseholdShareDelay
import com.pennywiseai.tracker.data.database.entity.HouseholdSharingMode
import com.pennywiseai.tracker.data.database.entity.HouseholdSyncStop
import com.pennywiseai.tracker.data.database.entity.TransactionType
import kotlinx.coroutines.flow.Flow
import java.math.BigDecimal
import java.time.LocalDateTime

/** A transaction a shared account would publish, with that account's delay. */
data class HouseholdCandidate(
    @ColumnInfo(name = "id") val id: Long,
    @ColumnInfo(name = "amount") val amount: BigDecimal,
    @ColumnInfo(name = "currency") val currency: String,
    @ColumnInfo(name = "merchant_name") val merchantName: String,
    @ColumnInfo(name = "date_time") val dateTime: LocalDateTime,
    @ColumnInfo(name = "created_at") val createdAt: LocalDateTime,
    @ColumnInfo(name = "delay") val delay: HouseholdShareDelay,
    @ColumnInfo(name = "shared_since") val sharedSince: Long,
    @ColumnInfo(name = "message_derived") val messageDerived: Boolean
)

/** One of my live entries and what became of the transaction it came from (null: hard-deleted). */
data class HouseholdEntryOrigin(
    @Embedded val entry: HouseholdEntryEntity,
    @ColumnInfo(name = "origin_deleted") val originDeleted: Boolean?,
    @ColumnInfo(name = "origin_type") val originType: TransactionType?
)

/**
 * The household tables. Every write is a plain INSERT/UPDATE/DELETE (no
 * `INSERT OR REPLACE`, which would cascade from `household`, and no SQL upsert,
 * which SQLite 3.18 lacks; Room's @Upsert tries the insert first in code).
 */
@Dao
interface HouseholdDao {

    // household

    /** V1 has at most one household; one I left or that stopped syncing stays readable. */
    @Query("SELECT * FROM household ORDER BY created_at DESC LIMIT 1")
    suspend fun household(): HouseholdEntity?

    @Query("SELECT * FROM household ORDER BY created_at DESC LIMIT 1")
    fun observeHousehold(): Flow<HouseholdEntity?>

    @Insert
    suspend fun insertHousehold(household: HouseholdEntity)

    @Update
    suspend fun updateHousehold(household: HouseholdEntity)

    @Query("UPDATE household SET sync_stopped = :reason WHERE id = :id")
    suspend fun stopSync(id: String, reason: HouseholdSyncStop)

    @Query("UPDATE household SET mailbox_cursor = :cursor WHERE id = :id")
    suspend fun setCursor(id: String, cursor: String)

    @Query("UPDATE household SET last_received_at = :at WHERE id = :id")
    suspend fun setReceived(id: String, at: Long)

    @Query("UPDATE household SET last_sent_at = :at WHERE id = :id")
    suspend fun setSent(id: String, at: Long)

    @Query("UPDATE household SET epoch = :epoch WHERE id = :id")
    suspend fun setEpoch(id: String, epoch: Long)

    @Query("UPDATE household SET sharing_mode = :mode WHERE id = :id")
    suspend fun setSharingMode(id: String, mode: HouseholdSharingMode)

    @Query("UPDATE household SET catchup_request_id = :requestId, catchup_progress = :progress WHERE id = :id")
    suspend fun setCatchup(id: String, requestId: String?, progress: String?)

    @Query("UPDATE household SET mailbox_token = NULL WHERE id = :id")
    suspend fun clearToken(id: String)

    /** Removes every household and, by cascade, its rows. V1 keeps one: pairing again replaces an ended one. */
    @Query("DELETE FROM household")
    suspend fun deleteHouseholds()

    // members and log

    @Query("SELECT * FROM household_member WHERE household_id = :householdId")
    suspend fun members(householdId: String): List<HouseholdMemberEntity>

    @Query("SELECT * FROM household_member WHERE household_id = :householdId")
    fun observeMembers(householdId: String): Flow<List<HouseholdMemberEntity>>

    @Upsert
    suspend fun upsertMember(member: HouseholdMemberEntity)

    @Query("UPDATE household_member SET left_at = :at WHERE household_id = :householdId AND uid = :uid AND left_at IS NULL")
    suspend fun markLeft(householdId: String, uid: String, at: Long)

    @Query("SELECT * FROM household_membership_log WHERE household_id = :householdId ORDER BY seq")
    suspend fun log(householdId: String): List<HouseholdMembershipLogEntity>

    @Insert
    suspend fun insertLog(entries: List<HouseholdMembershipLogEntity>)

    // records

    @Query("SELECT * FROM household_entry WHERE uid = :uid")
    suspend fun entry(uid: String): HouseholdEntryEntity?

    @Query("SELECT * FROM household_entry WHERE household_id = :householdId")
    suspend fun entries(householdId: String): List<HouseholdEntryEntity>

    @Query("SELECT * FROM household_entry WHERE uid IN (:uids)")
    suspend fun entries(uids: List<String>): List<HouseholdEntryEntity>

    @Upsert
    suspend fun upsertEntry(entry: HouseholdEntryEntity)

    @Query("DELETE FROM household_entry WHERE uid = :uid")
    suspend fun deleteEntry(uid: String)

    /** The mailbox took this exact revision. A later draft still keeps this copy for catch-up. */
    @Query("UPDATE household_entry SET released_record = :record WHERE uid = :uid")
    suspend fun setReleasedRecord(uid: String, record: String)

    @Query("UPDATE household_entry SET signature = :signature, possibly_released = :possiblyReleased WHERE uid = :uid AND revision = :revision")
    suspend fun setPublicationState(uid: String, revision: Long, signature: ByteArray?, possiblyReleased: Boolean)

    @Query(
        """
        SELECT e.*, t.is_deleted AS origin_deleted, t.transaction_type AS origin_type
        FROM household_entry e LEFT JOIN transactions t ON t.id = e.origin_transaction_id
        WHERE e.household_id = :householdId AND e.author_member_uid = :me AND e.tombstone = 0
        """
    )
    suspend fun myLiveEntries(householdId: String, me: String): List<HouseholdEntryOrigin>

    /** The restore rule: a restored database reuses row ids, so no link may survive it. */
    @Query("UPDATE household_entry SET origin_transaction_id = NULL")
    suspend fun clearOriginLinks()

    @Query("SELECT * FROM household_category WHERE uid = :uid")
    suspend fun category(uid: String): HouseholdCategoryEntity?

    @Query("SELECT * FROM household_category WHERE household_id = :householdId")
    suspend fun categories(householdId: String): List<HouseholdCategoryEntity>

    @Upsert
    suspend fun upsertCategory(category: HouseholdCategoryEntity)

    // outbox

    @Query("SELECT * FROM household_outbox WHERE household_id = :householdId")
    suspend fun outbox(householdId: String): List<HouseholdOutboxEntity>

    @Insert
    suspend fun insertOutbox(row: HouseholdOutboxEntity)

    @Query("DELETE FROM household_outbox WHERE household_id = :householdId AND kind = :kind AND record_uid = :recordUid")
    suspend fun deleteOutbox(householdId: String, kind: HouseholdOutboxKind, recordUid: String)

    @Query("UPDATE household_outbox SET batch_id = :batchId WHERE id IN (:ids)")
    suspend fun stampOutbox(ids: List<Long>, batchId: String)

    @Query("DELETE FROM household_outbox WHERE batch_id = :batchId")
    suspend fun deleteSent(batchId: String)

    /** Live drafts need current account consent. A tombstone only removes data already dispatched. */
    @Query(
        """
        SELECT COUNT(*) FROM household_outbox o
        JOIN household_entry e ON e.uid = o.record_uid
        LEFT JOIN transactions t ON t.id = e.origin_transaction_id
        LEFT JOIN household_account_share s ON s.bank_name = IFNULL(t.bank_name, '') AND s.account_last4 = IFNULL(t.account_number, '')
        WHERE o.batch_id = :batchId AND o.not_before <= :now AND
          (e.tombstone = 1 OR (s.shared = 1 AND t.is_deleted = 0 AND t.transaction_type IN ('EXPENSE', 'CREDIT')
             AND (:allowMessageDerived OR (t.sms_body IS NULL AND t.sms_sender IS NULL))))
        """
    )
    suspend fun eligibleEntriesInBatch(batchId: String, now: Long, allowMessageDerived: Boolean): Int

    @Query("SELECT EXISTS(SELECT 1 FROM household_outbox WHERE household_id = :householdId AND kind = 'ENTRY' AND record_uid = :uid)")
    suspend fun hasPendingEntry(householdId: String, uid: String): Boolean

    @Query("DELETE FROM household_outbox")
    suspend fun wipeOutbox()

    /** Earliest pending upload time, so a delayed run can be scheduled for it. */
    @Query("SELECT MIN(not_before) FROM household_outbox WHERE household_id = :householdId")
    suspend fun earliestNotBefore(householdId: String): Long?

    @Query("UPDATE household_outbox SET not_before = :at WHERE household_id = :householdId AND kind = 'ENTRY' AND record_uid = :entryUid AND not_before IS NULL")
    suspend fun release(householdId: String, entryUid: String, at: Long): Int

    // inbox

    @Query("SELECT * FROM household_inbox WHERE household_id = :householdId ORDER BY received_seq")
    suspend fun inbox(householdId: String): List<HouseholdInboxEntity>

    @Upsert
    suspend fun upsertInbox(row: HouseholdInboxEntity)

    @Query("DELETE FROM household_inbox WHERE batch_id = :batchId")
    suspend fun deleteInbox(batchId: String)

    // account sharing

    @Query("SELECT * FROM household_account_share")
    suspend fun shares(): List<HouseholdAccountShareEntity>

    @Query("SELECT * FROM household_account_share")
    fun observeShares(): Flow<List<HouseholdAccountShareEntity>>

    @Query("SELECT * FROM household_account_share WHERE bank_name = :bankName AND account_last4 = :accountLast4")
    suspend fun share(bankName: String, accountLast4: String): HouseholdAccountShareEntity?

    @Upsert
    suspend fun upsertShare(share: HouseholdAccountShareEntity)

    @Query("DELETE FROM household_account_share")
    suspend fun clearShares()

    /** Accounts with spending a household could see, for the share settings. */
    @Query(
        """
        SELECT DISTINCT IFNULL(bank_name, '') AS bank_name, IFNULL(account_number, '') AS account_last4 FROM transactions
        WHERE is_deleted = 0 AND transaction_type IN ('EXPENSE', 'CREDIT') ORDER BY bank_name, account_last4
        """
    )
    fun observeAccounts(): Flow<List<HouseholdAccount>>

    /** The latest spending of one account (or of all with [anyAccount]) that sharing would send, behind the same Play gate. */
    @Query(
        """
        SELECT amount, currency, merchant_name, date_time FROM transactions
        WHERE is_deleted = 0 AND transaction_type IN ('EXPENSE', 'CREDIT')
          AND (:anyAccount OR (IFNULL(bank_name, '') = :bankName AND IFNULL(account_number, '') = :accountLast4))
          AND (:allowMessageDerived OR (sms_body IS NULL AND sms_sender IS NULL))
        ORDER BY date_time DESC LIMIT 3
        """
    )
    suspend fun preview(anyAccount: Boolean, bankName: String, accountLast4: String, allowMessageDerived: Boolean): List<HouseholdPreviewRow>

    /** Turning an account off: nothing it queued goes out, edits to published entries included (tombstones still do). */
    @Query(
        """
        DELETE FROM household_outbox WHERE kind = 'ENTRY' AND record_uid IN (
          SELECT e.uid FROM household_entry e JOIN transactions t ON t.id = e.origin_transaction_id
          WHERE e.tombstone = 0 AND IFNULL(t.bank_name, '') = :bankName AND IFNULL(t.account_number, '') = :accountLast4)
        """
    )
    suspend fun unqueueAccount(bankName: String, accountLast4: String)

    /**
     * A new delay for what the account hasn't sent yet, counted from when it was queued: "ask me"
     * ([delayMillis] null) holds it for a tap. What "ask me" held (no send time) waits for its own tap, so a later
     * change never releases it; not called when leaving "ask me".
     */
    @Query(
        """
        UPDATE household_outbox SET not_before = created_at + :delayMillis WHERE kind = 'ENTRY' AND not_before IS NOT NULL AND record_uid IN (
          SELECT e.uid FROM household_entry e JOIN transactions t ON t.id = e.origin_transaction_id
          WHERE e.released_record IS NULL AND e.signature IS NULL AND IFNULL(t.bank_name, '') = :bankName AND IFNULL(t.account_number, '') = :accountLast4)
        """
    )
    suspend fun rescheduleAccount(bankName: String, accountLast4: String, delayMillis: Long?)

    /**
     * EXPENSE and CREDIT transactions of shared accounts created since [since]
     * (the earliest `shared_since`; each row is checked against its own account's
     * in code). Without [allowMessageDerived] only rows that came from no SMS or
     * bank notification: the Play gate.
     */
    @Query(
        """
        SELECT t.id, t.amount, t.currency, t.merchant_name, t.date_time, t.created_at, s.delay, s.shared_since, (t.sms_body IS NOT NULL OR t.sms_sender IS NOT NULL) AS message_derived
        FROM transactions t JOIN household_account_share s
          ON s.bank_name = IFNULL(t.bank_name, '') AND s.account_last4 = IFNULL(t.account_number, '')
        WHERE s.shared = 1 AND s.shared_since IS NOT NULL AND t.is_deleted = 0
          AND t.transaction_type IN ('EXPENSE', 'CREDIT') AND t.created_at >= :since
          AND (:allowMessageDerived OR (t.sms_body IS NULL AND t.sms_sender IS NULL))
        """
    )
    suspend fun candidates(since: LocalDateTime, allowMessageDerived: Boolean): List<HouseholdCandidate>
}
