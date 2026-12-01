package com.pennywiseai.shared.data.local.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import com.pennywiseai.shared.data.local.entity.SharedUnrecognizedSmsEntity

/**
 * Bank texts the parsers couldn't read, held until the user adds or dismisses them. Both remove
 * the row (and its text) for good: nothing is kept once it has been dealt with. An added text
 * leaves only a fingerprint on its transaction (CreateManualTransactionUseCase), never the text.
 */
@Dao
abstract class SharedUnrecognizedSmsDao {
    @Query("SELECT * FROM shared_unrecognized_sms WHERE is_deleted = 0 ORDER BY received_at_epoch_millis DESC, id DESC")
    abstract suspend fun getVisible(): List<SharedUnrecognizedSmsEntity>

    @Query("SELECT COUNT(*) FROM shared_unrecognized_sms WHERE is_deleted = 0")
    abstract suspend fun countVisible(): Int

    /**
     * False when the same text is already waiting. The sender is left out of the check: a
     * Shortcut's sender is whatever the user typed into it, and two automations can hand over
     * one message with and without one.
     */
    @Transaction
    open suspend fun insertIfNew(entity: SharedUnrecognizedSmsEntity): Boolean {
        if (countWithBody(entity.smsBody) > 0) return false
        return insert(entity) > 0
    }

    @Query("DELETE FROM shared_unrecognized_sms WHERE id = :id")
    abstract suspend fun delete(id: Long): Int

    @Query("DELETE FROM shared_unrecognized_sms")
    abstract suspend fun deleteAll()

    @Query("SELECT sms_body FROM shared_unrecognized_sms WHERE id = :id")
    abstract suspend fun bodyOf(id: Long): String?

    /** Every waiting copy of [body]: another copy of it was just saved. */
    @Query("DELETE FROM shared_unrecognized_sms WHERE sms_body = :body")
    abstract suspend fun deleteWithBody(body: String): Int

    @Query("SELECT COUNT(*) FROM shared_unrecognized_sms WHERE sms_body = :body")
    protected abstract suspend fun countWithBody(body: String): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insert(entity: SharedUnrecognizedSmsEntity): Long
}
