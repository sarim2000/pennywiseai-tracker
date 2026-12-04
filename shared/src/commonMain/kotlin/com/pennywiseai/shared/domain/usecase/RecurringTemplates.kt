@file:OptIn(kotlin.time.ExperimentalTime::class)

package com.pennywiseai.shared.domain.usecase

import com.pennywiseai.shared.PennyWiseSharedFacade
import com.pennywiseai.shared.data.SharedDataGraph
import com.pennywiseai.shared.data.SharedLedgerScope
import com.pennywiseai.shared.data.local.entity.SharedRecurringTemplateEntity
import com.pennywiseai.shared.data.util.currentTimeMillis
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

data class RecurringCatchUpResult(val written: Int, val failed: Int)

object RecurringTemplates {
    fun forProfile(profileId: String): ScopedRecurringTemplates =
        ScopedRecurringTemplates(SharedDataGraph.scope(profileId))

    fun forLedger(facade: PennyWiseSharedFacade): ScopedRecurringTemplates =
        ScopedRecurringTemplates(facade.ledgerScope)

    @Throws(Exception::class)
    suspend fun list(): List<SharedRecurringTemplateEntity> = forProfile(SharedDataGraph.activeProfileId()).list()

    @Throws(Exception::class)
    suspend fun save(template: SharedRecurringTemplateEntity, expectedRevision: Long?): Boolean =
        forProfile(SharedDataGraph.activeProfileId()).save(template, expectedRevision)

    @Throws(Exception::class)
    suspend fun delete(uid: String) = forProfile(SharedDataGraph.activeProfileId()).delete(uid)

    @Throws(Exception::class)
    suspend fun catchUp(): RecurringCatchUpResult = forProfile(SharedDataGraph.activeProfileId()).catchUp()
}

class ScopedRecurringTemplates internal constructor(private val scope: SharedLedgerScope) {
    private val graph get() = scope.graph()

    @Throws(Exception::class)
    suspend fun list(): List<SharedRecurringTemplateEntity> = graph.database.recurringTemplateDao().list()

    @Throws(Exception::class)
    suspend fun save(template: SharedRecurringTemplateEntity, expectedRevision: Long?): Boolean {
        val cleaned = template.copy(
            merchantName = template.merchantName.trim(),
            currency = template.currency.trim().uppercase(),
            category = template.category.trim().ifEmpty { "Others" },
            note = template.note?.trim()?.ifEmpty { null }
        )
        if (!cleaned.valid()) return false
        return graph.database.recurringTemplateDao().save(cleaned, expectedRevision, currentTimeMillis())
    }

    @Throws(Exception::class)
    suspend fun delete(uid: String) {
        graph.database.recurringTemplateDao().delete(uid)
    }

    @Throws(Exception::class)
    suspend fun catchUp(): RecurringCatchUpResult {
        val db = graph.database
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
