package com.pennywiseai.shared.domain.review

import androidx.room3.withReadTransaction
import androidx.room3.withWriteTransaction
import com.pennywiseai.shared.data.SharedDataGraph
import com.pennywiseai.shared.data.SharedLedgerScope
import com.pennywiseai.shared.data.SharedProfileSelection
import com.pennywiseai.shared.data.local.SharedDatabase
import com.pennywiseai.shared.data.local.entity.SharedCategoryEntity
import com.pennywiseai.shared.data.local.entity.SharedMerchantMappingEntity
import com.pennywiseai.shared.data.util.currentTimeMillis
import com.pennywiseai.shared.domain.merchants.MerchantClassifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

data class SharedReviewedMerchantCategoryChange(val merchant: String, val category: String, val fromCategory: String?)

data class SharedReviewedMerchantCategoryTransaction(
    val id: Long,
    val merchant: String,
    val amountMinor: Long,
    val currency: String,
    val occurredAtEpochMillis: Long
)

data class SharedReviewedMerchantCategoryItem(
    val merchant: String,
    val previousCategory: String?,
    val category: String,
    val fromCategory: String,
    val pastTransactions: List<SharedReviewedMerchantCategoryTransaction>
) {
    val pastTransactionCount: Int get() = pastTransactions.size
}

enum class SharedReviewedMerchantCategoryResult { APPLIED, UNCHANGED, STALE }

class SharedReviewedMerchantCategoryDraft internal constructor(
    internal val entries: List<ReviewedMerchantCategoryEntry>,
    internal val scope: SharedLedgerScope,
    internal val selection: SharedProfileSelection
) {
    val items: List<SharedReviewedMerchantCategoryItem> get() = entries.map { entry ->
        SharedReviewedMerchantCategoryItem(
            merchant = entry.displayMerchant,
            previousCategory = entry.mappings.firstOrNull()?.category,
            category = entry.category.name,
            fromCategory = entry.source.name,
            pastTransactions = entry.rows.map {
                SharedReviewedMerchantCategoryTransaction(it.id, it.merchant, it.amountMinor, it.currency, it.occurredAtEpochMillis)
            }
        )
    }
}

/** The projection includes the reviewed values and ledger versions without loading notes or account details. */
data class ReviewedMerchantCategoryRow(
    val id: Long,
    val merchant: String,
    val category: String,
    val transactionType: String,
    val occurredAtEpochMillis: Long,
    val amountMinor: Long,
    val currency: String,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
    val excludedFromAnalytics: Boolean
)

internal data class ReviewedMerchantCategoryEntry(
    val change: SharedReviewedMerchantCategoryChange,
    val displayMerchant: String,
    val category: SharedCategoryEntity,
    val source: SharedCategoryEntity,
    val mappings: List<SharedMerchantMappingEntity>,
    val rows: List<ReviewedMerchantCategoryRow>
)

/** The proposal learns one whole payee at a time and moves only the exact historical set shown on the phone. */
class ReviewedMerchantCategories internal constructor(private val scope: SharedLedgerScope) {
    @Throws(Exception::class)
    suspend fun prepare(changes: List<SharedReviewedMerchantCategoryChange>): SharedReviewedMerchantCategoryDraft =
        withContext(Dispatchers.Default) {
            val inputs = validatedMerchantCategoryChanges(changes)
            val selection = SharedDataGraph.currentSelection()
            check(isCurrent(selection)) { "This ledger session has ended." }
            val database = scope.graph().database
            val entries = database.withReadTransaction { readEntries(database, inputs) }
            currentCoroutineContext().ensureActive()
            check(isCurrent(selection)) { "This ledger session has changed." }
            SharedReviewedMerchantCategoryDraft(entries, scope, selection)
        }

    @Throws(Exception::class)
    suspend fun apply(
        draft: SharedReviewedMerchantCategoryDraft,
        isAuthorized: () -> Boolean
    ): SharedReviewedMerchantCategoryResult = withContext(Dispatchers.Default) {
        fun isLive() = draft.scope === scope && isCurrent(draft.selection)
        fun canCommit() = isLive() && isAuthorized()
        if (!canCommit()) return@withContext SharedReviewedMerchantCategoryResult.STALE

        try {
            val database = scope.graph().database
            database.withWriteTransaction {
                if (!canCommit()) return@withWriteTransaction SharedReviewedMerchantCategoryResult.STALE
                val current = try {
                    readEntries(database, draft.entries.map { it.change })
                } catch (_: IllegalArgumentException) {
                    return@withWriteTransaction SharedReviewedMerchantCategoryResult.STALE
                }
                if (current != draft.entries) return@withWriteTransaction SharedReviewedMerchantCategoryResult.STALE

                val now = currentTimeMillis()
                var changed = false
                val mappings = database.merchantMappingDao()
                val transactions = database.transactionDao()
                for (entry in current) {
                    currentCoroutineContext().ensureActive()
                    if (!canCommit()) throw ReviewExpired()
                    val previous = entry.mappings.firstOrNull()
                    val category = entry.category.name
                    if (previous?.category != category) {
                        mappings.upsert(
                            SharedMerchantMappingEntity(
                                merchantName = previous?.merchantName ?: entry.displayMerchant,
                                category = category,
                                createdAtEpochMillis = previous?.createdAtEpochMillis ?: now,
                                // Older archives can contain a future timestamp. Keep the reviewed
                                // winner ahead of any legacy case variants under the same key.
                                updatedAtEpochMillis = maxOf(now, previous?.updatedAtEpochMillis ?: now)
                            )
                        )
                        changed = true
                    }
                    if (entry.rows.isNotEmpty()) {
                        val count = transactions.updateReviewedMerchantRows(
                            entry.rows.map { it.id }, entry.source.name, category, now
                        )
                        if (count != entry.rows.size) throw ReviewExpired()
                        changed = true
                    }
                }
                currentCoroutineContext().ensureActive()
                if (!canCommit()) throw ReviewExpired()
                if (changed) SharedReviewedMerchantCategoryResult.APPLIED else SharedReviewedMerchantCategoryResult.UNCHANGED
            }
        } catch (_: ReviewExpired) {
            SharedReviewedMerchantCategoryResult.STALE
        } catch (failure: IllegalStateException) {
            if (isLive()) throw failure
            SharedReviewedMerchantCategoryResult.STALE
        }
    }

    private suspend fun readEntries(
        database: SharedDatabase,
        changes: List<SharedReviewedMerchantCategoryChange>
    ): List<ReviewedMerchantCategoryEntry> {
        val categories = database.categoryDao().listCategories()
        val transactions = database.transactionDao()
        val mappings = database.merchantMappingDao()
        var remaining = MAX_PAST_ROWS
        return changes.map { change ->
            currentCoroutineContext().ensureActive()
            val category = requireNotNull(categories.resolve(change.category)) { "Choose an existing destination category." }
            val source = requireNotNull(categories.resolve(change.fromCategory ?: DEFAULT_SOURCE)) {
                "Choose an existing source category."
            }
            val existing = mappings.matchingMappings(change.merchant)
            val displayMerchant = requireNotNull(transactions.capturedMerchantName(change.merchant) ?: existing.firstOrNull()?.merchantName) {
                "Choose a merchant in this ledger."
            }.trim()
            val rows = if (source.id == category.id) {
                emptyList()
            } else {
                transactions.merchantCategoryRows(
                    change.merchant, source.name, MerchantClassifier.transactionTypes(category.isIncome), remaining + 1
                )
            }
            require(rows.size <= remaining) { "This proposal matches more than 500 transactions. Review a smaller batch." }
            remaining -= rows.size
            ReviewedMerchantCategoryEntry(change, displayMerchant, category, source, existing, rows)
        }
    }

    private fun isCurrent(selection: SharedProfileSelection): Boolean =
        scope.available && SharedDataGraph.isCurrent(scope) && SharedDataGraph.currentSelection() === selection

    private class ReviewExpired : IllegalStateException()

    private companion object {
        const val MAX_PAST_ROWS = 500
        const val DEFAULT_SOURCE = "Others"
    }
}

internal fun validatedMerchantCategoryChanges(changes: List<SharedReviewedMerchantCategoryChange>): List<SharedReviewedMerchantCategoryChange> {
    require(changes.size in 1..20) { "Give between 1 and 20 merchant mappings." }
    val keys = mutableSetOf<String>()
    return changes.map { change ->
        val merchant = merchantCategoryText(change.merchant)
        require(!MerchantClassifier.isPlaceholder(merchant)) { "Choose a merchant, not a payment channel." }
        require(keys.add(MerchantClassifier.key(merchant))) { "A merchant is listed more than once." }
        SharedReviewedMerchantCategoryChange(
            merchant, merchantCategoryText(change.category), change.fromCategory?.let(::merchantCategoryText)
        )
    }
}

private fun merchantCategoryText(raw: String): String {
    val text = raw.trim()
    require(raw.length <= 100 && text.any { !it.isWhitespace() && it.category != CharCategory.FORMAT } && raw.none {
        it.isISOControl() || it.category == CharCategory.LINE_SEPARATOR || it.category == CharCategory.PARAGRAPH_SEPARATOR ||
            (it.category == CharCategory.FORMAT && it != '\u200C' && it != '\u200D')
    }) { "Use a name up to 100 characters on one line." }
    return text
}

private fun List<SharedCategoryEntity>.resolve(wanted: String): SharedCategoryEntity? =
    firstOrNull { it.name == wanted } ?: singleOrNull { it.name.equals(wanted, ignoreCase = true) }
