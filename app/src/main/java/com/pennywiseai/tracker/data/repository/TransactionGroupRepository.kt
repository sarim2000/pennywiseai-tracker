package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.dao.TransactionGroupDao
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.ledger.totalsType
import com.pennywiseai.tracker.data.trip.TripBackfill
import com.pennywiseai.tracker.data.trip.TripNudges
import com.pennywiseai.tracker.data.trip.backfillWindowEnd
import com.pennywiseai.tracker.data.trip.tripBackfillOf
import com.pennywiseai.tracker.utils.Money
import com.pennywiseai.tracker.utils.sumByCurrency
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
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
 * between your own accounts isn't a total of anything, unless it counts as spent or
 * invested ([totalsType]).
 */
fun groupTotalsOf(transactions: List<TransactionEntity>): GroupTotals = GroupTotals(
    expense = transactions
        .filter { it.totalsType == TransactionType.EXPENSE || it.totalsType == TransactionType.CREDIT }
        .sumByCurrency({ it.currency }, { it.amount }),
    income = transactions
        .filter { it.totalsType == TransactionType.INCOME }
        .sumByCurrency({ it.currency }, { it.amount }),
    invested = transactions
        .filter { it.totalsType == TransactionType.INVESTMENT }
        .sumByCurrency({ it.currency }, { it.amount })
)

/** One account's share of a group. [label] is "Bank ••1234", or null for rows with no account. */
data class AccountShare(val label: String?, val totals: GroupTotals)

/**
 * A group's totals split per account, by the same [groupTotalsOf] rules as the
 * group total, largest first. Accounts whose rows count toward no figure (only
 * transfers) are left out.
 */
fun accountSharesOf(transactions: List<TransactionEntity>): List<AccountShare> =
    transactions
        .groupBy { it.bankName?.takeIf(String::isNotBlank)?.let { bank -> bank to it.accountNumber } }
        .map { (key, txns) ->
            AccountShare(key?.let { (bank, last4) -> AccountBalanceEntity.accountLabel(bank, last4) }, groupTotalsOf(txns))
        }
        .filter { share -> share.totals.all().isNotEmpty() }
        // ponytail: orders by the biggest single figure; currencies aren't converted, which is fine for ordering only.
        .sortedByDescending { share -> share.totals.all().maxOf { it.amount } }

private fun GroupTotals.all(): List<Money> = expense.values + invested.values + income.values

@Singleton
class TransactionGroupRepository @Inject constructor(
    private val groupDao: TransactionGroupDao,
    private val tripNudges: TripNudges
) {
    private companion object {
        const val BACKFILL_LIMIT = 500
    }

    fun getAllGroups(): Flow<List<TransactionGroupEntity>> = groupDao.getAllGroups()

    /**
     * Live [GroupSummary] per group; empty list when there are no groups.
     * All groups' transactions come from a single query (rather than one
     * reactive query per group), so DB work stays constant as groups grow.
     */
    fun observeGroupSummaries(): Flow<List<GroupSummary>> =
        combine(getAllGroups(), groupDao.getAllGroupedTransactions()) { groups, transactions ->
            val byGroup = transactions.groupBy { it.groupId }
            groups.map { group -> buildSummary(group, byGroup[group.id].orEmpty()) }
        }

    private fun buildSummary(
        group: TransactionGroupEntity,
        transactions: List<TransactionEntity>
    ): GroupSummary {
        val totals = groupTotalsOf(transactions)
        return GroupSummary(group, transactions.size, totals.expense, totals.income, totals.invested)
    }

    fun getTransactionsForGroup(groupId: Long): Flow<List<TransactionEntity>> =
        groupDao.getTransactionsForGroup(groupId)

    /**
     * Every group with its live transactions (newest first), from one query for all
     * groups, like [observeGroupSummaries]: a flow per group re-ran a query per group
     * on every transactions write.
     */
    fun observeGroupsWithTransactions(): Flow<List<Pair<TransactionGroupEntity, List<TransactionEntity>>>> =
        combine(getAllGroups(), groupDao.getAllGroupedTransactions()) { groups, transactions ->
            val byGroup = transactions.groupBy { it.groupId }
            groups.map { group -> group to byGroup[group.id].orEmpty().sortedByDescending { it.dateTime } }
        }

    fun getRecentUngroupedTransactions(profileId: Long? = null): Flow<List<TransactionEntity>> =
        groupDao.getRecentUngroupedTransactions(profileId)

    fun searchUngroupedTransactions(query: String): Flow<List<TransactionEntity>> =
        groupDao.searchUngroupedTransactions(query)

    suspend fun getGroupById(id: Long): TransactionGroupEntity? = groupDao.getGroupById(id)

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

    /** Throws [TripOverlapException] when the trip window changed and now overlaps another trip. */
    suspend fun updateGroup(group: TransactionGroupEntity) {
        groupDao.updateGroupChecked(group.copy(updatedAt = LocalDateTime.now()))
        // An end date (or no longer a trip) ends the "still on your trip?" question. After the write, never inside it.
        if (group.tripStart == null || group.tripEnd != null) tripNudges.clear(group.id)
    }

    /** "Stop trip": the window ends now, in one conditional UPDATE. False when it wasn't running. */
    suspend fun stopTrip(groupId: Long, now: LocalDateTime = LocalDateTime.now()): Boolean {
        val stopped = groupDao.stopTripIfRunning(groupId, now) > 0
        if (stopped) tripNudges.clear(groupId)
        return stopped
    }

    /** "Mark all as reimbursable": the ids it changed, in one database transaction. Empty when nothing qualified. */
    suspend fun markGroupReimbursable(groupId: Long, candidateIds: List<Long>): List<Long> =
        if (candidateIds.isEmpty()) emptyList() else groupDao.markGroupReimbursable(groupId, candidateIds, LocalDateTime.now())

    /** Puts back exactly what [markGroupReimbursable] returned. */
    suspend fun undoGroupReimbursable(ids: List<Long>) {
        if (ids.isNotEmpty()) groupDao.undoGroupReimbursable(ids, LocalDateTime.now())
    }

    suspend fun deleteGroup(groupId: Long) {
        val group = groupDao.getGroupById(groupId) ?: return
        groupDao.unlinkAndDeleteGroup(group)
        tripNudges.clear(groupId)
    }

    suspend fun addTransactionToGroup(transactionId: Long, groupId: Long) {
        groupDao.addToGroup(transactionId, groupId)
        groupDao.touchGroup(groupId, LocalDateTime.now())
    }

    /** Existing ungrouped rows that would have auto-joined this trip; empty for a plain group. */
    suspend fun tripBackfillCandidates(groupId: Long, now: LocalDateTime = LocalDateTime.now()): TripBackfill {
        val trip = groupDao.getGroupById(groupId) ?: return TripBackfill(emptyList(), false)
        val start = trip.tripStart ?: return TripBackfill(emptyList(), false)
        // Nothing dated in the future is offered, even for a trip with no end. The query already
        // leaves out the trip's exclusions; the shared rule re-checks the rest. One row over the
        // limit tells us the list is cut.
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
