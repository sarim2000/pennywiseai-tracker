package com.pennywiseai.tracker.data.database.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import com.pennywiseai.core.dates.LocalDateTime
import com.pennywiseai.core.dates.currentDateTime
import com.pennywiseai.core.decimal.Decimal
import com.pennywiseai.core.decimal.Decimals
import com.pennywiseai.core.decimal.minus
import com.pennywiseai.core.decimal.plus
import com.pennywiseai.tracker.data.database.entity.LinkedTransaction
import com.pennywiseai.tracker.data.database.entity.RefundLinkEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.rules.MoneyBack
import kotlinx.coroutines.flow.Flow

/**
 * Money back (#1525): links between a purchase and the incoming transactions that paid it
 * back, and the two totals on `transactions` that mirror them. A link counts only while
 * both of its rows are live (not soft-deleted); [syncRefundTotals] re-derives the totals
 * from that, so call it for both sides after any change to a link or to a linked row.
 */
@Dao
interface RefundLinkDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertLinks(links: List<RefundLinkEntity>): List<Long>

    @Query("DELETE FROM refund_links WHERE purchase_id = :purchaseId AND refund_id = :refundId")
    suspend fun deleteLink(purchaseId: Long, refundId: Long): Int

    @Query("SELECT * FROM refund_links ORDER BY id")
    suspend fun getAllLinks(): List<RefundLinkEntity>

    @Query("SELECT * FROM refund_links WHERE purchase_id = :transactionId OR refund_id = :transactionId")
    suspend fun getLinksOf(transactionId: Long): List<RefundLinkEntity>

    /** The live incoming transactions that paid [purchaseId] back, oldest first. */
    @Transaction
    @Query("""
        SELECT t.*, l.amount AS link_amount FROM refund_links l
        JOIN transactions t ON t.id = l.refund_id
        WHERE l.purchase_id = :purchaseId AND t.is_deleted = 0
        ORDER BY t.date_time, t.id
    """)
    fun observeRefundsOf(purchaseId: Long): Flow<List<LinkedTransaction>>

    /** The live purchases that [refundId] paid back, oldest first. */
    @Transaction
    @Query("""
        SELECT t.*, l.amount AS link_amount FROM refund_links l
        JOIN transactions t ON t.id = l.purchase_id
        WHERE l.refund_id = :refundId AND t.is_deleted = 0
        ORDER BY t.date_time, t.id
    """)
    fun observePurchasesOf(refundId: Long): Flow<List<LinkedTransaction>>

    /**
     * What could have paid a purchase in [currency] back, from [since] on, newest first:
     * live money received that isn't a loan repayment, one leg of a paired transfer or put
     * toward a goal, and isn't linked to [purchaseId] already. The currency matches in any
     * case, as [link] does. `date_time` compares as text, so [since] is a lower bound only:
     * the caller filters on the parsed date. Rows with nothing left to link are the caller's
     * to drop too ([TransactionEntity.refundLinkedTotal] is their linked part).
     */
    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE transaction_type = 'INCOME' AND is_deleted = 0 AND UPPER(currency) = UPPER(:currency)
          AND date_time >= :since AND loan_id IS NULL AND transfer_pair_id IS NULL
          AND id NOT IN (SELECT refund_id FROM refund_links WHERE purchase_id = :purchaseId)
          AND id NOT IN (SELECT transaction_id FROM goal_contributions WHERE transaction_id IS NOT NULL)
        ORDER BY date_time DESC, id DESC
    """)
    suspend fun getRefundCandidates(purchaseId: Long, currency: String, since: LocalDateTime): List<TransactionEntity>

    /**
     * What a payment in [currency] could have paid back, before [until]: live purchases that
     * can take money back ([MoneyBack.canBePurchase], not put toward a goal) and aren't
     * linked to [refundId] already, from [since] on, plus those waiting to be paid back from
     * any day, with something left to come back. Not one already marked paid back: [link]
     * would drop that mark, and with it an old reimbursement link (#1389) to another payment.
     * Card purchases only with [includeCredit] (the
     * user counts card spend), so they can't fill [limit] and then be dropped. Waiting ones
     * first, then newest first, at most [limit]. `date_time` compares as text, so both bounds are loose: the caller filters
     * on the parsed date. Amounts compare as REAL here, so the caller keeps the exact check
     * on what is left ([TransactionEntity.refundedTotal] is the linked part).
     */
    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE (transaction_type = 'EXPENSE' OR (:includeCredit AND transaction_type = 'CREDIT'))
          AND is_deleted = 0 AND UPPER(currency) = UPPER(:currency)
          AND date_time < :until AND (date_time >= :since OR reimbursement_status = 'PENDING')
          AND loan_id IS NULL AND lent_shares_total IS NULL
          AND (reimbursement_status IS NULL OR reimbursement_status = 'PENDING')
          AND (refunded_total IS NULL OR CAST(refunded_total AS REAL) < CAST(amount AS REAL))
          AND id NOT IN (SELECT purchase_id FROM refund_links WHERE refund_id = :refundId)
          AND id NOT IN (SELECT transaction_id FROM goal_contributions WHERE transaction_id IS NOT NULL)
        ORDER BY CASE WHEN reimbursement_status = 'PENDING' THEN 1 ELSE 0 END DESC, date_time DESC, id DESC
        LIMIT :limit
    """)
    suspend fun getPurchaseCandidates(
        refundId: Long,
        currency: String,
        since: LocalDateTime,
        until: LocalDateTime,
        includeCredit: Boolean,
        limit: Int,
    ): List<TransactionEntity>

    @Query("SELECT * FROM transactions WHERE id = :id")
    suspend fun getTransaction(id: Long): TransactionEntity?

    /** Ids on the other side of [transactionId]'s links, live or not. */
    @Query("""
        SELECT refund_id FROM refund_links WHERE purchase_id = :transactionId
        UNION SELECT purchase_id FROM refund_links WHERE refund_id = :transactionId
    """)
    suspend fun getCounterpartIds(transactionId: Long): List<Long>

    @Query("""
        SELECT l.amount FROM refund_links l JOIN transactions t ON t.id = l.refund_id
        WHERE l.purchase_id = :purchaseId AND t.is_deleted = 0
    """)
    suspend fun getLiveAmountsAsPurchase(purchaseId: Long): List<Decimal>

    @Query("""
        SELECT l.amount FROM refund_links l JOIN transactions t ON t.id = l.purchase_id
        WHERE l.refund_id = :refundId AND t.is_deleted = 0
    """)
    suspend fun getLiveAmountsAsRefund(refundId: Long): List<Decimal>

    @Query("UPDATE transactions SET refunded_total = :total, updated_at = strftime('%Y-%m-%dT%H:%M:%f', 'now', 'localtime') WHERE id = :transactionId")
    suspend fun setRefundedTotal(transactionId: Long, total: Decimal?)

    @Query("UPDATE transactions SET refund_linked_total = :total, updated_at = strftime('%Y-%m-%dT%H:%M:%f', 'now', 'localtime') WHERE id = :transactionId")
    suspend fun setRefundLinkedTotal(transactionId: Long, total: Decimal?)

    /**
     * Re-derives both refund totals of [transactionId] from its live links, the one source
     * of truth; a no-op (no `updated_at` bump) for a total that already agrees. A deleted row
     * has neither: a link counts only while both its rows are live. Its links stay, and its
     * restore syncs it again.
     */
    @Transaction
    suspend fun syncRefundTotals(transactionId: Long) {
        val current = getTransaction(transactionId) ?: return
        val refunded = if (current.isDeleted) null else getLiveAmountsAsPurchase(transactionId).sumOrNull()
        if (!sameAmount(refunded, current.refundedTotal)) setRefundedTotal(transactionId, refunded)
        val linked = if (current.isDeleted) null else getLiveAmountsAsRefund(transactionId).sumOrNull()
        if (!sameAmount(linked, current.refundLinkedTotal)) setRefundLinkedTotal(transactionId, linked)
    }

    /** [syncRefundTotals] for [transactionId] and every row linked to it: after it's deleted or restored. */
    @Transaction
    suspend fun syncWithCounterparts(transactionId: Long) {
        syncRefundTotals(transactionId)
        getCounterpartIds(transactionId).forEach { syncRefundTotals(it) }
    }

    @Query("SELECT EXISTS(SELECT 1 FROM goal_contributions WHERE transaction_id = :transactionId)")
    suspend fun isGoalLinked(transactionId: Long): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM refund_links WHERE purchase_id = :purchaseId AND refund_id = :refundId)")
    suspend fun isLinked(purchaseId: Long, refundId: Long): Boolean

    /**
     * Whether [transactionId] has any money-back link, on either side, to a live or deleted
     * row. The totals skip links to deleted rows, so they can't answer this: a link that
     * counts again once its row is restored still rules out a loan, split or goal.
     */
    @Query("SELECT EXISTS(SELECT 1 FROM refund_links WHERE purchase_id = :transactionId OR refund_id = :transactionId)")
    suspend fun hasLinks(transactionId: Long): Boolean

    /** Every row with a money-back link to a live row, on either side ([hasLiveLinks]). */
    @Query("""
        SELECT l.purchase_id FROM refund_links l JOIN transactions t ON t.id = l.refund_id WHERE t.is_deleted = 0
        UNION
        SELECT l.refund_id FROM refund_links l JOIN transactions t ON t.id = l.purchase_id WHERE t.is_deleted = 0
    """)
    suspend fun getLiveLinkedIds(): List<Long>

    /** [hasLinks] on the purchase side only. */
    @Query("SELECT EXISTS(SELECT 1 FROM refund_links WHERE purchase_id = :transactionId)")
    suspend fun hasLinksAsPurchase(transactionId: Long): Boolean

    /** [hasLinks] on the refund side only. */
    @Query("SELECT EXISTS(SELECT 1 FROM refund_links WHERE refund_id = :transactionId)")
    suspend fun hasLinksAsRefund(transactionId: Long): Boolean

    /**
     * Whether [transactionId] has a link to a live row, on either side: what rules out a
     * loan, split, goal, transfer or a link-breaking edit. A link to a row in the trash
     * counts in no total, so it doesn't block the user from a row they can't unlink; if that
     * row is restored, [dropBrokenLinks] drops the link when this row can't hold it any more.
     */
    @Query("""
        SELECT EXISTS(
            SELECT 1 FROM refund_links l JOIN transactions t ON t.id = l.refund_id
            WHERE l.purchase_id = :transactionId AND t.is_deleted = 0
        ) OR EXISTS(
            SELECT 1 FROM refund_links l JOIN transactions t ON t.id = l.purchase_id
            WHERE l.refund_id = :transactionId AND t.is_deleted = 0
        )
    """)
    suspend fun hasLiveLinks(transactionId: Long): Boolean

    /** [hasLiveLinks] on the purchase side only. */
    @Query("""
        SELECT EXISTS(
            SELECT 1 FROM refund_links l JOIN transactions t ON t.id = l.refund_id
            WHERE l.purchase_id = :transactionId AND t.is_deleted = 0
        )
    """)
    suspend fun hasLiveLinksAsPurchase(transactionId: Long): Boolean

    /** [hasLiveLinks] on the refund side only. */
    @Query("""
        SELECT EXISTS(
            SELECT 1 FROM refund_links l JOIN transactions t ON t.id = l.purchase_id
            WHERE l.refund_id = :transactionId AND t.is_deleted = 0
        )
    """)
    suspend fun hasLiveLinksAsRefund(transactionId: Long): Boolean

    /** Drops the old reimbursement mark: the links say what came back now. */
    @Query("UPDATE transactions SET reimbursement_status = NULL, reimbursed_by_id = NULL, updated_at = strftime('%Y-%m-%dT%H:%M:%f', 'now', 'localtime') WHERE id = :purchaseId AND (reimbursement_status IS NOT NULL OR reimbursed_by_id IS NOT NULL)")
    suspend fun clearReimbursement(purchaseId: Long)

    /** A linked refund already counts against its purchase: it no longer moves a budget itself. */
    @Query("UPDATE transactions SET budget_impact_type = NULL, budget_category = NULL, updated_at = strftime('%Y-%m-%dT%H:%M:%f', 'now', 'localtime') WHERE id = :refundId AND (budget_impact_type IS NOT NULL OR budget_category IS NOT NULL)")
    suspend fun clearBudgetImpact(refundId: Long)

    /** Whether [purchase] may take money back: [MoneyBack.canBePurchase] and not put toward a goal. */
    suspend fun canTakeMoneyBack(purchase: TransactionEntity): Boolean =
        MoneyBack.canBePurchase(purchase) && !isGoalLinked(purchase.id)

    /**
     * Whether [refund] may pay money back: [MoneyBack.canBeRefund] and not put toward a goal.
     * A goal contribution can't sit on a linked row, so linking one would lock its edits.
     */
    suspend fun canPayMoneyBack(refund: TransactionEntity): Boolean =
        MoneyBack.canBeRefund(refund) && !isGoalLinked(refund.id)

    /**
     * Links [purchaseId] to each requested refund in order, under the rules of #1525: a
     * purchase that can take money back ([canTakeMoneyBack]), refunds that can pay it
     * ([canPayMoneyBack]) in the same currency and not linked to it yet, and never more
     * than is left on the purchase or free on the refund. A request with an amount links
     * exactly that or is skipped; one without takes the smaller of the two, as the picker
     * fills a purchase. Linking clears the refund's own budget impact. The purchase stays
     * "waiting to be paid back" until nothing is left on it; an old "paid back" label with
     * no payment goes, since a payment is linked now. Returns the links made, as
     * (refund id, amount).
     */
    @Transaction
    suspend fun link(purchaseId: Long, requests: List<Pair<Long, Decimal?>>, now: LocalDateTime = currentDateTime()): List<Pair<Long, Decimal>> {
        val purchase = getTransaction(purchaseId)?.takeIf { canTakeMoneyBack(it) } ?: return emptyList()
        var left = MoneyBack.leftOn(purchase)
        val made = mutableListOf<Pair<Long, Decimal>>()
        for ((refundId, requested) in requests) {
            if (left.signum() <= 0) break
            if (refundId == purchaseId || isLinked(purchaseId, refundId)) continue
            val refund = getTransaction(refundId) ?: continue
            if (!canPayMoneyBack(refund) || !refund.currency.equals(purchase.currency, ignoreCase = true)) continue
            val room = MoneyBack.freeOn(refund).min(left)
            val amount = requested ?: room
            if (amount.signum() <= 0 || amount > room) continue
            insertLinks(listOf(RefundLinkEntity(purchaseId = purchaseId, refundId = refundId, amount = amount, createdAt = now)))
            clearBudgetImpact(refundId)
            syncRefundTotals(refundId)
            made += refundId to amount
            left -= amount
        }
        if (made.isNotEmpty()) {
            syncRefundTotals(purchaseId)
            val waiting = purchase.reimbursementStatus == com.pennywiseai.tracker.data.database.entity.ReimbursementStatus.PENDING
            if (!waiting || left.signum() <= 0) clearReimbursement(purchaseId)
        }
        return made
    }

    /**
     * [link] the other way round, from the payment's screen: links [refundId] to each of
     * [purchaseIds] in order, each taking the smaller of what is left on it and what is still
     * free on the payment, until nothing is free. Same rules as [link], one purchase at a
     * time. Returns the links made, as (purchase id, amount).
     */
    @Transaction
    suspend fun linkPurchases(refundId: Long, purchaseIds: List<Long>, now: LocalDateTime = currentDateTime()): List<Pair<Long, Decimal>> {
        val made = mutableListOf<Pair<Long, Decimal>>()
        for (purchaseId in purchaseIds) {
            val refund = getTransaction(refundId) ?: break
            if (MoneyBack.freeOn(refund).signum() <= 0) break
            link(purchaseId, listOf(refundId to null), now).forEach { (_, amount) -> made += purchaseId to amount }
        }
        return made
    }

    /**
     * The safety net under every whole-row write (#1525): drops [transactionId]'s links that
     * no longer hold, so a path that didn't refuse the edit can't leave money back on a row
     * that can't hold it (another currency or type, a loan or split, a goal, an amount below
     * its links). Both ends of each link are checked: restoring a row can bring back a link
     * that the other row, edited meanwhile, can't take any more. A deleted row keeps its
     * links. Then re-syncs it and every row it was linked to.
     */
    @Transaction
    suspend fun dropBrokenLinks(transactionId: Long) {
        val links = getLinksOf(transactionId)
        if (links.isEmpty()) return
        val rows = (links.flatMap { listOf(it.purchaseId, it.refundId) }.toSet()).associateWith { getTransaction(it) }
        // Amounts over live counterparts only: a link to a deleted row doesn't count, as in the totals.
        val purchaseHolds = mutableMapOf<Long, Boolean>()
        val refundHolds = mutableMapOf<Long, Boolean>()
        suspend fun holdsAsPurchase(row: TransactionEntity) = purchaseHolds.getOrPut(row.id) {
            MoneyBack.holdsAsPurchase(row) && !isGoalLinked(row.id) &&
                getLiveAmountsAsPurchase(row.id).fold(Decimals.ZERO, Decimal::add) <= row.amount
        }
        // A refund given a budget impact while its purchase was in the trash would count twice.
        suspend fun holdsAsRefund(row: TransactionEntity) = refundHolds.getOrPut(row.id) {
            MoneyBack.holdsAsRefund(row) && row.budgetImpactType == null && !isGoalLinked(row.id) &&
                getLiveAmountsAsRefund(row.id).fold(Decimals.ZERO, Decimal::add) <= row.amount
        }
        val broken = links.filter { link ->
            val purchase = rows[link.purchaseId]
            val refund = rows[link.refundId]
            purchase == null || refund == null || !purchase.currency.equals(refund.currency, ignoreCase = true) ||
                !holdsAsPurchase(purchase) || !holdsAsRefund(refund)
        }
        if (broken.isEmpty()) return
        broken.forEach { deleteLink(it.purchaseId, it.refundId) }
        syncRefundTotals(transactionId)
        broken.forEach { syncRefundTotals(if (it.purchaseId == transactionId) it.refundId else it.purchaseId) }
    }

    /** Removes the link between [purchaseId] and [refundId] and re-syncs both. */
    @Transaction
    suspend fun unlink(purchaseId: Long, refundId: Long) {
        if (deleteLink(purchaseId, refundId) == 0) return
        syncRefundTotals(purchaseId)
        syncRefundTotals(refundId)
    }

    @Query("DELETE FROM refund_links WHERE purchase_id = :id OR refund_id = :id")
    suspend fun deleteLinksOf(id: Long)

    /**
     * A duplicate's links move to the row that survives it (#1525), oldest link first, each
     * only where it fits: the keeper can take that side ([MoneyBack.holdsAsPurchase] /
     * [MoneyBack.holdsAsRefund], no goal), in the same currency, with no link to the same
     * row already, and within its amount after its own links and those already moved. The
     * keeper's own links always stay; a moved link that doesn't fit is dropped. Then every
     * row involved is synced. Callers soft-delete [fromId] in the same transaction.
     */
    @Transaction
    suspend fun moveLinksToKeeper(fromId: Long, toId: Long) {
        if (fromId == toId) return
        val moving = getLinksOf(fromId).sortedBy { it.id }
        if (moving.isEmpty()) return
        val counterparts = getCounterpartIds(fromId)
        deleteLinksOf(fromId)
        val keeper = getTransaction(toId)
        if (keeper != null) {
            val goal = isGoalLinked(toId)
            var asPurchase = getLiveAmountsAsPurchase(toId).fold(Decimals.ZERO, Decimal::add)
            var asRefund = getLiveAmountsAsRefund(toId).fold(Decimals.ZERO, Decimal::add)
            for (link in moving) {
                val onPurchaseSide = link.purchaseId == fromId
                val otherId = if (onPurchaseSide) link.refundId else link.purchaseId
                if (otherId == toId) continue
                val other = getTransaction(otherId) ?: continue
                if (goal || !other.currency.equals(keeper.currency, ignoreCase = true)) continue
                // A link to a row in the trash counts nowhere, so it takes none of the keeper's room.
                val share = if (other.isDeleted) Decimals.ZERO else link.amount
                if (onPurchaseSide) {
                    if (!MoneyBack.holdsAsPurchase(keeper) || isLinked(toId, otherId) || asPurchase + share > keeper.amount) continue
                    insertLinks(listOf(link.copy(id = 0, purchaseId = toId)))
                    asPurchase += share
                } else {
                    if (!MoneyBack.holdsAsRefund(keeper) || isLinked(otherId, toId) || asRefund + share > keeper.amount) continue
                    insertLinks(listOf(link.copy(id = 0, refundId = toId)))
                    // As link() does: the keeper now counts against a purchase, not a budget of its own.
                    // A link to a purchase in the trash counts nowhere, so the keeper keeps its impact.
                    if (!other.isDeleted) clearBudgetImpact(toId)
                    asRefund += share
                }
            }
        }
        syncRefundTotals(fromId)
        syncRefundTotals(toId)
        counterparts.forEach { syncRefundTotals(it) }
    }
}

private fun List<Decimal>.sumOrNull(): Decimal? = if (isEmpty()) null else fold(Decimals.ZERO, Decimal::add)

private fun sameAmount(a: Decimal?, b: Decimal?): Boolean =
    if (a == null || b == null) a == b else a.compareTo(b) == 0
