package com.pennywiseai.shared.data.local.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import com.pennywiseai.shared.data.local.entity.SharedTagEntity
import com.pennywiseai.shared.data.local.entity.SharedTagWithCount
import com.pennywiseai.shared.data.local.entity.SharedTransactionTagEntity
import com.pennywiseai.shared.domain.tags.Tags

/**
 * Tags and which live transactions carry them. Only live rows count: a deleted transaction's links
 * are removed by the delete itself ([SharedLedgerDao.softDelete]), and the reads here skip deleted
 * rows as well. A tag nothing carries any more is removed in the same write.
 */
@Dao
abstract class SharedTagDao {
    /** Every tag a live transaction carries, by name, with how many carry it. */
    @Query(
        """
        SELECT t.id AS id, t.name AS name, COUNT(x.transaction_id) AS transaction_count
        FROM shared_tags t
        INNER JOIN shared_transaction_tags x ON x.tag_id = t.id
        INNER JOIN shared_transactions tr ON tr.id = x.transaction_id AND tr.is_deleted = 0
        GROUP BY t.id
        ORDER BY t.name_key
    """
    )
    abstract suspend fun tagsInUse(): List<SharedTagWithCount>

    @Query(
        """
        SELECT t.* FROM shared_tags t
        INNER JOIN shared_transaction_tags x ON x.tag_id = t.id
        WHERE x.transaction_id = :transactionId
        ORDER BY t.name_key
    """
    )
    abstract suspend fun tagsOf(transactionId: Long): List<SharedTagEntity>

    @Query(
        """
        SELECT x.transaction_id FROM shared_transaction_tags x
        INNER JOIN shared_transactions tr ON tr.id = x.transaction_id AND tr.is_deleted = 0
        WHERE x.tag_id = :tagId
    """
    )
    abstract suspend fun transactionIdsWith(tagId: Long): List<Long>

    /**
     * Makes [names] the tags of the live row [transactionId], creating any it doesn't find (a name
     * differing only in case or spacing is the same tag) and removing the ones left out. Saving the
     * same set again changes nothing. [TransactionGoneException] when the row was deleted.
     */
    @Transaction
    internal open suspend fun setTags(transactionId: Long, names: List<String>, now: Long) {
        if (liveRows(transactionId) == 0) throw TransactionGoneException()
        deleteLinksOf(transactionId)
        Tags.distinct(names).forEach { name ->
            val key = Tags.key(name) ?: return@forEach
            val tagId = tagIdByKey(key) ?: insertTag(SharedTagEntity(name = name, nameKey = key, createdAtEpochMillis = now))
            insertLink(SharedTransactionTagEntity(transactionId = transactionId, tagId = tagId))
        }
        deleteUnusedTags()
    }

    @Query("SELECT COUNT(*) FROM shared_transactions WHERE id = :id AND is_deleted = 0")
    protected abstract suspend fun liveRows(id: Long): Int

    @Query("SELECT id FROM shared_tags WHERE name_key = :key")
    protected abstract suspend fun tagIdByKey(key: String): Long?

    @Insert
    protected abstract suspend fun insertTag(row: SharedTagEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertLink(row: SharedTransactionTagEntity)

    @Query("DELETE FROM shared_transaction_tags WHERE transaction_id = :transactionId")
    protected abstract suspend fun deleteLinksOf(transactionId: Long)

    @Query("DELETE FROM shared_tags WHERE id NOT IN (SELECT tag_id FROM shared_transaction_tags)")
    protected abstract suspend fun deleteUnusedTags()
}
