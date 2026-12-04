package com.pennywiseai.shared.domain.review

import androidx.room3.withReadTransaction
import androidx.room3.withWriteTransaction
import com.pennywiseai.shared.data.SharedDataGraph
import com.pennywiseai.shared.data.SharedLedgerScope
import com.pennywiseai.shared.data.SharedProfileSelection
import com.pennywiseai.shared.data.local.SharedDatabase
import com.pennywiseai.shared.data.local.entity.SharedCategoryEntity
import com.pennywiseai.shared.data.local.entity.SharedTagEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionWithSplits
import com.pennywiseai.shared.data.util.currentTimeMillis
import com.pennywiseai.shared.domain.tags.Tags
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

data class SharedReviewedTransactionChange(
    val id: Long,
    val category: String?,
    val tags: List<String>?,
    val excludedFromAnalytics: Boolean?
)

data class SharedReviewedTransactionItem(
    val id: Long,
    val merchant: String,
    val amountMinor: Long,
    val currency: String,
    val occurredAtEpochMillis: Long,
    val beforeCategory: String?,
    val category: String?,
    val beforeTags: List<String>?,
    val tags: List<String>?,
    val beforeExcluded: Boolean,
    val excludedFromAnalytics: Boolean?
)

class SharedReviewedTransactionDraft internal constructor(
    internal val entries: List<ReviewedTransactionEntry>,
    internal val scope: SharedLedgerScope,
    internal val selection: SharedProfileSelection
) {
    val items: List<SharedReviewedTransactionItem> get() = entries.map { it.item }
}

enum class SharedReviewedTransactionResult { APPLIED, UNCHANGED, STALE }

internal data class ReviewedTransactionEntry(
    val row: SharedTransactionWithSplits,
    val category: SharedCategoryEntity?,
    val tags: List<SharedTagEntity>?,
    val item: SharedReviewedTransactionItem
)

/** Only the three visible metadata fields can be staged. Approval rechecks the ledger snapshot under the writer lock. */
class ReviewedTransactionEdits internal constructor(private val scope: SharedLedgerScope) {
    @Throws(Exception::class)
    suspend fun prepare(changes: List<SharedReviewedTransactionChange>): SharedReviewedTransactionDraft =
        withContext(Dispatchers.Default) {
            require(changes.size in 1..100 && changes.map { it.id }.distinct().size == changes.size)
            val selection = SharedDataGraph.currentSelection()
            check(selection.profileId == scope.profileId && isCurrent(selection))
            val database = scope.graph().database
            val entries = database.withReadTransaction {
                val categories = database.categoryDao().listCategories()
                val knownTags = database.tagDao().tagsInUse().associate { Tags.key(it.name) to it.name }
                changes.map { readEntry(database, it, categories, knownTags) }
                    .also { require(countNewTags(it, knownTags.keys) <= 20) }
            }
            currentCoroutineContext().ensureActive()
            check(isCurrent(selection))
            SharedReviewedTransactionDraft(entries, scope, selection)
        }

    @Throws(Exception::class)
    suspend fun apply(
        draft: SharedReviewedTransactionDraft,
        isAuthorized: () -> Boolean
    ): SharedReviewedTransactionResult = withContext(Dispatchers.Default) {
        fun canCommit() = draft.scope === scope && isCurrent(draft.selection) && isAuthorized()
        if (!canCommit()) return@withContext SharedReviewedTransactionResult.STALE
        val database = scope.graph().database
        try {
            database.withWriteTransaction {
                if (!canCommit() || !matchesSnapshot(database, draft.entries)) {
                    return@withWriteTransaction SharedReviewedTransactionResult.STALE
                }
                val now = currentTimeMillis()
                var changed = false
                for (entry in draft.entries) {
                    currentCoroutineContext().ensureActive()
                    if (!canCommit()) throw AuthorizationExpired()
                    val row = entry.row.transaction
                    val category = entry.item.category ?: row.category
                    val excluded = entry.item.excludedFromAnalytics ?: row.excludedFromAnalytics
                    val tags = entry.item.tags
                    if (category != row.category || excluded != row.excludedFromAnalytics) {
                        database.transactionDao().update(row.copy(
                            category = category, excludedFromAnalytics = excluded, updatedAtEpochMillis = now
                        ))
                        changed = true
                    }
                    if (tags != null && tags.keys() != entry.item.beforeTags.orEmpty().keys()) {
                        database.tagDao().setTags(row.id, tags, now)
                        changed = true
                    }
                }
                currentCoroutineContext().ensureActive()
                if (!canCommit()) throw AuthorizationExpired()
                if (changed) SharedReviewedTransactionResult.APPLIED else SharedReviewedTransactionResult.UNCHANGED
            }
        } catch (_: AuthorizationExpired) {
            SharedReviewedTransactionResult.STALE
        }
    }

    private suspend fun readEntry(
        database: SharedDatabase,
        change: SharedReviewedTransactionChange,
        categories: List<SharedCategoryEntity>,
        knownTags: Map<String?, String>
    ): ReviewedTransactionEntry {
        require(change.id > 0 && (change.category != null || change.tags != null || change.excludedFromAnalytics != null))
        val withSplits = requireNotNull(database.transactionDao().getWithSplitsById(change.id))
        val row = withSplits.transaction
        require(!row.isDeleted)
        val category = change.category?.let { raw ->
            val name = raw.trim()
            require(raw.length <= 100 && name.isNotEmpty() && raw.none(Char::isISOControl))
            val target = requireNotNull(categories.firstOrNull { it.name == name }
                ?: categories.singleOrNull { it.name.equals(name, ignoreCase = true) })
            if (target.name != row.category) {
                require(row.transactionType != "TRANSFER" && withSplits.splits.isEmpty())
                require(target.isIncome == (row.transactionType == "INCOME"))
            }
            target
        }
        val tags = change.tags?.let { names ->
            require(names.size <= 10 && names.all(::validTag))
            Tags.distinct(names).map { knownTags[Tags.key(it)] ?: it }
        }
        val beforeTags = tags?.let { database.tagDao().tagsOf(row.id) }
        val item = SharedReviewedTransactionItem(
            row.id, row.merchantName, row.amountMinor, row.currency, row.occurredAtEpochMillis,
            category?.let { row.category }, category?.name, beforeTags?.map { it.name },
            tags, row.excludedFromAnalytics, change.excludedFromAnalytics
        )
        return ReviewedTransactionEntry(withSplits, category, beforeTags, item)
    }

    private suspend fun matchesSnapshot(database: SharedDatabase, entries: List<ReviewedTransactionEntry>): Boolean {
        val categoryDao = database.categoryDao()
        val tagDao = database.tagDao()
        val knownTags = tagDao.tagsInUse().associate { Tags.key(it.name) to it.name }
        if (countNewTags(entries, knownTags.keys) > 20) return false
        for (entry in entries) {
            if (database.transactionDao().getWithSplitsById(entry.row.transaction.id) != entry.row) return false
            if (entry.category != null && categoryDao.getById(entry.category.id) != entry.category) return false
            if (entry.tags != null && tagDao.tagsOf(entry.row.transaction.id) != entry.tags) return false
            if (entry.item.tags.orEmpty().any { knownTags[Tags.key(it)]?.let { saved -> saved != it } == true }) return false
        }
        return true
    }

    private fun countNewTags(entries: List<ReviewedTransactionEntry>, known: Set<String?>): Int =
        entries.flatMap { it.item.tags.orEmpty() }.keys().count { it !in known }

    private fun isCurrent(selection: SharedProfileSelection): Boolean =
        scope.available && SharedDataGraph.isCurrent(scope) && SharedDataGraph.currentSelection() === selection

    private fun List<String>.keys(): Set<String> = mapNotNull(Tags::key).toSet()

    private fun validTag(name: String): Boolean =
        name.length <= 40 && name.any { !it.isWhitespace() && it.category != CharCategory.FORMAT } && name.none {
            it.isISOControl() || (it.category == CharCategory.FORMAT && it != '\u200C' && it != '\u200D')
        }

    private class AuthorizationExpired : IllegalStateException()
}
