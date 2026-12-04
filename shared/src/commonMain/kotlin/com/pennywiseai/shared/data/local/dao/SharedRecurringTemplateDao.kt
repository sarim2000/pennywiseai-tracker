package com.pennywiseai.shared.data.local.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Upsert
import com.pennywiseai.shared.data.local.entity.SharedRecurringTemplateEntity

@Dao
abstract class SharedRecurringTemplateDao {
    @Query("SELECT * FROM shared_recurring_templates ORDER BY is_active DESC, next_due_date, merchant_name COLLATE NOCASE")
    abstract suspend fun list(): List<SharedRecurringTemplateEntity>

    @Query("SELECT uid FROM shared_recurring_templates WHERE is_active = 1 AND next_due_date <= :today ORDER BY next_due_date, uid")
    abstract suspend fun dueIds(today: String): List<String>

    @Transaction
    internal open suspend fun save(
        template: SharedRecurringTemplateEntity,
        expectedRevision: Long?,
        now: Long
    ): Boolean {
        val prior = byUid(template.uid)
        if (prior?.updatedAtEpochMillis != expectedRevision) return false
        val revision = maxOf(now, (prior?.updatedAtEpochMillis ?: 0) + 1)
        upsert(template.copy(updatedAtEpochMillis = revision))
        return true
    }

    @Query("SELECT * FROM shared_recurring_templates WHERE uid = :uid")
    protected abstract suspend fun byUid(uid: String): SharedRecurringTemplateEntity?

    @Upsert
    protected abstract suspend fun upsert(template: SharedRecurringTemplateEntity)

    @Query("DELETE FROM shared_recurring_templates WHERE uid = :uid")
    abstract suspend fun delete(uid: String)
}
