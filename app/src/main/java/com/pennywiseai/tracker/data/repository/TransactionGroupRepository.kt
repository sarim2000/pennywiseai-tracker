@file:OptIn(ExperimentalCoroutinesApi::class)

package com.pennywiseai.tracker.data.repository

import kotlinx.coroutines.ExperimentalCoroutinesApi

import com.pennywiseai.tracker.data.database.dao.TransactionGroupDao
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.utils.Money
import com.pennywiseai.tracker.utils.sumByCurrency
import com.pennywiseai.tracker.data.trip.TripBackfill
import com.pennywiseai.tracker.data.trip.TripNudges
import com.pennywiseai.tracker.data.trip.backfillWindowEnd
import com.pennywiseai.tracker.data.trip.tripBackfillOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import com.pennywiseai.tracker.data.demo.DemoModeManager
import com.pennywiseai.tracker.data.demo.DemoDataStore
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A group with its aggregate figures. Totals are kept per-currency because a
 * group can mix currencies and summing across them is meaningless (hard
 * constraint 2). Keyed by currency code. Shared by the groups screen and the
 * Home "Groups" section so the two can never disagree.
 */
data class GroupSummary(
    val group: TransactionGroupEntity,
    val transactionCount: Int,
    val expenseByCurrency: Map<String, Money>,
    val incomeByCurrency: Map<String, Money>,
    val investedByCurrency: Map<String, Money> = emptyMap()
) {
    val hasExpense: Boolean get() = expenseByCurrency.values.any { it.isPositive }
    val hasIncome: Boolean get() = incomeByCurrency.values.any { it.isPositive }
    val hasInvested: Boolean get() = investedByCurrency.values.any { it.isPositive }
}

/** A group's per-currency totals, split by what the money did. */
data class GroupTotals(
    val expense: Map<String, Money>,
    val income: Map<String, Money>,
    val invested: Map<String, Money>
)

/**
 * The one definition of a group's totals, used by every screen that shows
 * them. Investments get their own figure (#837): they aren't spending, but a
 * group that holds nothing else used to show "No transactions yet" under a
 * non-zero item count. Transfers stay out of every figure — money moving
 * between your own accounts isn't a total of anything.
 */
fun groupTotalsOf(transactions: List<TransactionEntity>): GroupTotals = GroupTotals(
    expense = transactions
        .filter { it.transactionType == TransactionType.EXPENSE || it.transactionType == TransactionType.CREDIT }
        .sumByCurrency({ it.currency }, { it.amount }),
    income = transactions
        .filter { it.transactionType == TransactionType.INCOME }
        .sumByCurrency({ it.currency }, { it.amount }),
    invested = transactions
        .filter { it.transactionType == TransactionType.INVESTMENT }
        .sumByCurrency({ it.currency }, { it.amount })
)

@Singleton
class TransactionGroupRepository @Inject constructor(
    private val groupDao: TransactionGroupDao,
    private val tripNudges: TripNudges? = null,
    private val demoModeManager: DemoModeManager? = null,
    private val demoDataStore: DemoDataStore? = null
) {
    private companion object {
        const val BACKFILL_LIMIT = 500
    }
    private fun <T> withDemoBranch(
        demoFlow: () -> Flow<T>,
        realFlow: () -> Flow<T>
    ): Flow<T> {
        val dmm = demoModeManager ?: return realFlow()
        return dmm.isDemoModeActive.flatMapLatest { isDemo ->
            if (isDemo && demoDataStore != null) demoFlow() else realFlow()
        }
    }

    fun getAllGroups(): Flow<List<TransactionGroupEntity>> = withDemoBranch(
        demoFlow = { demoDataStore!!.groups },
        realFlow = { groupDao.getAllGroups() }
    )

    /**
     * Live [GroupSummary] per group; empty list when there are no groups.
     * All groups' transactions come from a single query (rather than one
     * reactive query per group), so DB work stays constant as groups grow.
     */
    fun observeGroupSummaries(): Flow<List<GroupSummary>> = withDemoBranch(
        demoFlow = {
            combine(demoDataStore!!.groups, demoDataStore.transactions) { groups, transactions ->
                val byGroup = transactions
                    .filter { !it.isDeleted && it.duplicateOfId == null && it.groupId != null }
                    .groupBy { it.groupId }
                groups.map { group -> buildSummary(group, byGroup[group.id].orEmpty()) }
            }
        },
        realFlow = {
            combine(groupDao.getAllGroups(), groupDao.getAllGroupedTransactions()) { groups, transactions ->
                val byGroup = transactions.groupBy { it.groupId }
                groups.map { group -> buildSummary(group, byGroup[group.id].orEmpty()) }
            }
        }
    )

    private fun buildSummary(
        group: TransactionGroupEntity,
        transactions: List<TransactionEntity>
    ): GroupSummary {
        val totals = groupTotalsOf(transactions)
        return GroupSummary(group, transactions.size, totals.expense, totals.income, totals.invested)
    }

    fun getTransactionsForGroup(groupId: Long): Flow<List<TransactionEntity>> = withDemoBranch(
        demoFlow = {
            demoDataStore!!.transactions.map { list ->
                list.filter { !it.isDeleted && it.duplicateOfId == null && it.groupId == groupId }
            }
        },
        realFlow = { groupDao.getTransactionsForGroup(groupId) }
    )

    fun getTransactionCount(groupId: Long): Flow<Int> = withDemoBranch(
        demoFlow = {
            demoDataStore!!.transactions.map { list ->
                list.count { !it.isDeleted && it.duplicateOfId == null && it.groupId == groupId }
            }
        },
        realFlow = { groupDao.getTransactionCount(groupId) }
    )

    fun getRecentUngroupedTransactions(): Flow<List<TransactionEntity>> = withDemoBranch(
        demoFlow = {
            demoDataStore!!.transactions.map { list ->
                list.filter { !it.isDeleted && it.duplicateOfId == null && it.groupId == null }
            }
        },
        realFlow = { groupDao.getRecentUngroupedTransactions() }
    )

    fun searchUngroupedTransactions(query: String): Flow<List<TransactionEntity>> = withDemoBranch(
        demoFlow = {
            demoDataStore!!.transactions.map { list ->
                list.filter {
                    !it.isDeleted && it.duplicateOfId == null && it.groupId == null &&
                        (it.merchantName.contains(query, true) || it.category.contains(query, true))
                }
            }
        },
        realFlow = { groupDao.searchUngroupedTransactions(query) }
    )

    suspend fun getGroupById(id: Long): TransactionGroupEntity? {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.groups.value.firstOrNull { it.id == id }
        }
        return groupDao.getGroupById(id)
    }

    suspend fun createGroup(
        name: String,
        note: String?,
        tripStart: LocalDateTime? = null,
        tripEnd: LocalDateTime? = null
    ): Long {
        val group = TransactionGroupEntity(
            name = name.trim(),
            note = note?.trim()?.takeIf { it.isNotEmpty() },
            tripStart = tripStart,
            tripEnd = tripStart?.let { tripEnd }
        )
        return groupDao.insertGroupChecked(group)
    }

    suspend fun updateGroup(group: TransactionGroupEntity) {
        groupDao.updateGroupChecked(group.copy(updatedAt = LocalDateTime.now()))
        if (group.tripStart == null || group.tripEnd != null) tripNudges?.clear(group.id)
    }

    /** "Stop trip": the window ends now, in one conditional UPDATE. False when it wasn't running. */
    suspend fun stopTrip(groupId: Long, now: LocalDateTime = LocalDateTime.now()): Boolean {
        val stopped = groupDao.stopTripIfRunning(groupId, now) > 0
        if (stopped) tripNudges?.clear(groupId)
        return stopped
    }

    suspend fun deleteGroup(groupId: Long) {
        val group = groupDao.getGroupById(groupId) ?: return
        groupDao.unlinkAndDeleteGroup(group)
        tripNudges?.clear(groupId)
    }

    suspend fun addTransactionToGroup(transactionId: Long, groupId: Long) {
        groupDao.addToGroup(transactionId, groupId)
        groupDao.touchGroup(groupId, LocalDateTime.now())
    }

    /** Existing ungrouped rows that would have auto-joined this trip; empty for a plain group. */
    suspend fun tripBackfillCandidates(groupId: Long, now: LocalDateTime = LocalDateTime.now()): TripBackfill {
        val trip = groupDao.getGroupById(groupId) ?: return TripBackfill(emptyList(), false)
        val start = trip.tripStart ?: return TripBackfill(emptyList(), false)
        val fetched = groupDao.getTripBackfillCandidates(groupId, start, backfillWindowEnd(trip.tripEnd, now), BACKFILL_LIMIT + 1)
        return tripBackfillOf(fetched, trip, now, BACKFILL_LIMIT)
    }

    /** Links all of [transactionIds] in one database transaction. */
    suspend fun addTransactionsToGroup(transactionIds: List<Long>, groupId: Long) {
        if (transactionIds.isNotEmpty()) groupDao.addAllToGroup(transactionIds, groupId, LocalDateTime.now())
    }

    suspend fun createGroupWithTransaction(name: String, note: String?, transactionId: Long): Long {
        val group = TransactionGroupEntity(
            name = name.trim(),
            note = note?.trim()?.takeIf { it.isNotEmpty() }
        )
        return groupDao.createGroupAndLink(group, transactionId)
    }

    /** Removes the row only if it is still in [groupId]; false when it had moved. */
    suspend fun removeTransactionFromGroupIfIn(transactionId: Long, groupId: Long): Boolean =
        groupDao.removeFromGroupIfIn(transactionId, groupId)

    suspend fun removeTransactionFromGroup(transactionId: Long) {
        groupDao.removeFromGroup(transactionId)
    }
}
