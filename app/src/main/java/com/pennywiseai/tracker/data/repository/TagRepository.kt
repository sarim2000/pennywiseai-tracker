@file:OptIn(ExperimentalCoroutinesApi::class)

package com.pennywiseai.tracker.data.repository

import kotlinx.coroutines.ExperimentalCoroutinesApi

import kotlinx.coroutines.flow.flatMapLatest
import com.pennywiseai.tracker.data.demo.DemoModeManager
import com.pennywiseai.tracker.data.demo.DemoDataStore

import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.dao.TagDao
import com.pennywiseai.tracker.data.database.entity.TagEntity
import com.pennywiseai.tracker.data.database.entity.TransactionTagCrossRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages the many-to-many relationship between transactions and free-text
 * [TagEntity]s. Tags are created on demand: setting a tag name that doesn't
 * exist yet inserts a new row, otherwise the existing tag is reused.
 */
@Singleton
class TagRepository @Inject constructor(
    private val database: PennyWiseDatabase,
    private val tagDao: TagDao,
    private val demoModeManager: DemoModeManager? = null,
    private val demoDataStore: DemoDataStore? = null
) {
    private fun <T> withDemoBranch(
        demoFlow: () -> Flow<T>,
        realFlow: () -> Flow<T>
    ): Flow<T> {
        val dmm = demoModeManager ?: return realFlow()
        return dmm.isDemoModeActive.flatMapLatest { isDemo ->
            if (isDemo && demoDataStore != null) demoFlow() else realFlow()
        }
    }

    // Ordered, single-consumer queue for tag writes (#710). setTagsForTransaction
    // is a replace-all, so concurrent callers (e.g. rapid edits in the quick
    // picker) could otherwise land out of order and persist a stale set, or lose
    // one transaction's edits when the caller retargets to another. Enqueuing
    // preserves send order and a single consumer applies them FIFO.
    private val tagWriteScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tagWriteQueue = Channel<Pair<Long, List<String>>>(Channel.UNLIMITED)

    init {
        tagWriteScope.launch {
            for ((transactionId, tagNames) in tagWriteQueue) {
                runCatching { setTagsForTransaction(transactionId, tagNames) }
            }
        }
    }

    /**
     * Enqueue a replace-all tag write applied in FIFO order on a single
     * consumer, so rapid or interleaved calls can't reorder or lose data.
     * Prefer this over calling [setTagsForTransaction] directly from UI that
     * fires many quick edits.
     */
    fun enqueueSetTags(transactionId: Long, tagNames: List<String>) {
        tagWriteQueue.trySend(transactionId to tagNames)
    }

    fun observeAllTags(): Flow<List<TagEntity>> = withDemoBranch(
        demoFlow = {
            demoDataStore!!.tags.map { tagMap ->
                val names = (tagMap.values.flatten() + listOf("NEEDS", "WANTS")).distinct()
                names.mapIndexed { idx, name -> TagEntity(id = 7000L + idx, name = name) }
            }
        },
        realFlow = { tagDao.getAllTags() }
    )

    /** All tag names currently in use, for autocomplete suggestions. */
    fun observeAllTagNames(): Flow<List<String>> = withDemoBranch(
        demoFlow = {
            demoDataStore!!.tags.map { tagMap ->
                (tagMap.values.flatten() + listOf("NEEDS", "WANTS")).distinct()
            }
        },
        realFlow = { tagDao.getAllTags().map { tags -> tags.map { it.name } } }
    )

    fun observeTagsForTransaction(transactionId: Long): Flow<List<TagEntity>> = withDemoBranch(
        demoFlow = {
            demoDataStore!!.tags.map { tags ->
                (tags[transactionId] ?: emptyList()).mapIndexed { idx, name -> TagEntity(id = 7000L + idx, name = name) }
            }
        },
        realFlow = { tagDao.getTagsForTransaction(transactionId) }
    )

    fun observeTagNamesForTransaction(transactionId: Long): Flow<List<String>> = withDemoBranch(
        demoFlow = { demoDataStore!!.tags.map { it[transactionId] ?: emptyList() } },
        realFlow = { tagDao.getTagsForTransaction(transactionId).map { tags -> tags.map { it.name } } }
    )

    /**
     * Emits a map of transactionId -> list of tag names, used by search and
     * analytics which need every transaction's tags in one pass.
     */
    fun observeTransactionTagNames(): Flow<Map<Long, List<String>>> = withDemoBranch(
        demoFlow = { demoDataStore!!.tags },
        realFlow = {
            tagDao.getAllTransactionTagPairs().map { pairs ->
                pairs.groupBy({ it.transactionId }, { it.name })
            }
        }
    )

    suspend fun getTagNamesForTransaction(transactionId: Long, bypassDemo: Boolean = false): List<String> {
        if (!bypassDemo && demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.tags.value[transactionId] ?: emptyList()
        }
        return tagDao.getTagsForTransactionSync(transactionId).map { it.name }
    }

    suspend fun initializeDefaultTags() {
        getOrCreateTag("NEEDS")
        getOrCreateTag("WANTS")
    }

    /**
     * Returns the id of the tag with [name], creating it if necessary. Returns
     * -1 for a blank name (which is never persisted).
     */
    suspend fun getOrCreateTag(name: String): Long {
        val normalized = name.trim()
        if (normalized.isEmpty()) return -1L
        tagDao.getTagByName(normalized)?.let { return it.id }
        val inserted = tagDao.insertTag(TagEntity(name = normalized))
        // IGNORE conflict returns -1 on a race; re-read the existing row.
        return if (inserted != -1L) inserted else tagDao.getTagByName(normalized)?.id ?: -1L
    }

    /**
     * Adds and removes specific tags on a transaction without touching the rest
     * of its set.
     *
     * This is what a rule uses. Reading the current tags, editing that list and
     * writing it back would race a manual tag edit made in between — the rule
     * would then persist its stale snapshot and silently drop the user's change.
     * Inserting and deleting only the named pairs (IGNORE on an existing pair)
     * has no such window, and every step joins one database transaction.
     *
     * @return true when at least one tag was actually added or removed — false
     *   for a no-op such as adding a tag already present, so callers don't
     *   report an update that changed nothing.
     */
    suspend fun applyTagChanges(transactionId: Long, add: List<String>, remove: List<String>): Boolean {
        // Mutual exclusivity: adding NEEDS removes WANTS, and adding WANTS removes NEEDS
        val effectiveAdd = add.toList()
        val effectiveRemove = remove.toMutableList()
        if (effectiveAdd.any { it.equals("NEEDS", ignoreCase = true) }) {
            effectiveRemove.add("WANTS")
        }
        if (effectiveAdd.any { it.equals("WANTS", ignoreCase = true) }) {
            effectiveRemove.add("NEEDS")
        }

        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            val current = demoDataStore.tags.value[transactionId] ?: emptyList()
            var newTags = (current + effectiveAdd - effectiveRemove.toSet()).distinct()
            if (newTags.any { it.equals("NEEDS", ignoreCase = true) } && newTags.any { it.equals("WANTS", ignoreCase = true) }) {
                newTags = newTags.filterNot { it.equals("WANTS", ignoreCase = true) }
            }
            demoDataStore.saveTags(transactionId, newTags)
            return true
        }
        return database.withTransaction {
            var changed = false
            for (name in effectiveAdd) {
                val tagId = getOrCreateTag(name)
                if (tagId > 0L && tagDao.insertCrossRef(TransactionTagCrossRef(transactionId, tagId)) != -1L) {
                    changed = true
                }
            }
            for (name in effectiveRemove) {
                val tagId = tagDao.getTagByName(name.trim())?.id ?: continue
                if (tagDao.deleteCrossRef(transactionId, tagId) > 0) changed = true
            }
            if (changed) tagDao.deleteOrphanTags()
            changed
        }
    }

    /**
     * Replaces the full set of tags on a transaction with [tagNames]
     * (deduplicated, case-insensitively). Enforces mutual exclusivity between
     * NEEDS and WANTS. Creates any missing tags and prunes tags that no longer
     * reference any transaction.
     */
    suspend fun setTagsForTransaction(transactionId: Long, tagNames: List<String>, bypassDemo: Boolean = false) {
        val sanitizedTagNames = if (tagNames.any { it.equals("NEEDS", ignoreCase = true) } &&
            tagNames.any { it.equals("WANTS", ignoreCase = true) }) {
            tagNames.filterNot { it.equals("WANTS", ignoreCase = true) }
        } else {
            tagNames
        }

        if (!bypassDemo && demoModeManager?.isDemoActive == true && demoDataStore != null) {
            demoDataStore.saveTags(transactionId, sanitizedTagNames)
            return
        }
        // Atomic: a crash/cancellation between the delete and the re-insert would
        // otherwise silently strip a transaction's tags. Room's withTransaction is
        // reentrant, so getOrCreateTag's inner DAO calls join this transaction.
        database.withTransaction {
            tagDao.deleteCrossRefsForTransaction(transactionId)

            val tagIds = sanitizedTagNames
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase() }
                .map { getOrCreateTag(it) }
                .filter { it > 0L }
                .distinct()

            if (tagIds.isNotEmpty()) {
                tagDao.insertCrossRefs(tagIds.map { TransactionTagCrossRef(transactionId, it) })
            }
            tagDao.deleteOrphanTags()
        }
    }
}