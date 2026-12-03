@file:OptIn(kotlin.time.ExperimentalTime::class)

package com.pennywiseai.shared.domain.usecase

import com.pennywiseai.shared.data.SharedDataGraph
import com.pennywiseai.shared.data.local.entity.SharedRecurringTemplateEntity
import com.pennywiseai.shared.data.util.currentTimeMillis
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

data class RecurringCatchUpResult(val written: Int, val failed: Int)

object RecurringTemplates {
    @Throws(Exception::class)
    suspend fun list(): List<SharedRecurringTemplateEntity> = SharedDataGraph.getInstance().database.recurringTemplateDao().list()

    @Throws(Exception::class)
    suspend fun save(template: SharedRecurringTemplateEntity, expectedRevision: Long?): Boolean {
        val cleaned = template.copy(
            merchantName = template.merchantName.trim(),
            currency = template.currency.trim().uppercase(),
            category = template.category.trim().ifEmpty { "Others" },
            note = template.note?.trim()?.ifEmpty { null }
        )
        if (!cleaned.valid()) return false
        return SharedDataGraph.getInstance().database.recurringTemplateDao().save(cleaned, expectedRevision, currentTimeMillis())
    }

    @Throws(Exception::class)
    suspend fun delete(uid: String) {
        SharedDataGraph.getInstance().database.recurringTemplateDao().delete(uid)
    }

    @Throws(Exception::class)
    suspend fun catchUp(): RecurringCatchUpResult {
        val db = SharedDataGraph.getInstance().database
        val now = currentTimeMillis()
        val zone = TimeZone.currentSystemDefault()
        val today = Instant.fromEpochMilliseconds(now).toLocalDateTime(zone).date
        var written = 0
        var failed = 0
        for (uid in db.recurringTemplateDao().dueIds(today.toString())) {
            try {
                if (db.ledgerDao().materializeRecurring(uid, today, zone, now)) written++
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                failed++
            }
        }
        return RecurringCatchUpResult(written, failed)
    }
}
