@file:OptIn(ExperimentalCoroutinesApi::class)

package com.pennywiseai.tracker.data.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import com.pennywiseai.tracker.data.demo.DemoModeManager
import com.pennywiseai.tracker.data.demo.DemoDataStore

import com.pennywiseai.tracker.data.currency.CurrencyConversionService
import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.dao.TransactionLinkDao
import com.pennywiseai.tracker.data.database.dao.TransactionSplitDao
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionLinkEntity
import com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import java.math.BigDecimal
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Summary of link offsets for a transaction.
 */
data class LinkedTransactionSummary(
    val transactionId: Long,
    val totalExpenseOffset: BigDecimal = BigDecimal.ZERO,
    val totalIncomeOffset: BigDecimal = BigDecimal.ZERO,
    val linkCount: Int = 0
) {
    /** Net amount for an expense transaction given its original amount */
    fun netExpense(originalAmount: BigDecimal): BigDecimal =
        originalAmount - totalExpenseOffset

    /** True if reimbursements exceed the original expense */
    fun isReimbursementEarnings(originalAmount: BigDecimal): Boolean =
        totalExpenseOffset > originalAmount

    /** The earnings amount (if totalExpenseOffset > originalAmount) */
    fun reimbursementEarnings(originalAmount: BigDecimal): BigDecimal =
        (totalExpenseOffset - originalAmount).coerceAtLeast(BigDecimal.ZERO)

    /** Net remaining unspent amount for an income transaction */
    fun netIncome(originalAmount: BigDecimal): BigDecimal =
        (originalAmount - totalIncomeOffset).coerceAtLeast(BigDecimal.ZERO)
}

/**
 * A single linked transaction displayed in the link detail sheet.
 */
data class LinkedItem(
    val linkId: Long,
    val linkedTransaction: TransactionEntity,
    /** The offset amount in the current transaction's currency */
    val linkAmount: BigDecimal,
    /** The offset amount in the counterpart transaction's currency */
    val counterAmount: BigDecimal,
    val createdAt: LocalDateTime
)

/**
 * Data needed to render the linked transactions bottom sheet.
 */
data class LinkedTransactionDetailData(
    val currentTransaction: TransactionEntity? = null,
    val linkedItems: List<LinkedItem> = emptyList(),
    val totalOffset: BigDecimal = BigDecimal.ZERO,
    val netAmount: BigDecimal = BigDecimal.ZERO,
    val isEarnings: Boolean = false,
    val earningsAmount: BigDecimal = BigDecimal.ZERO
)

@Singleton
class TransactionLinkRepository @Inject constructor(
    private val transactionLinkDao: TransactionLinkDao,
    private val transactionDao: TransactionDao,
    private val currencyConversionService: CurrencyConversionService,
    private val demoModeManager: DemoModeManager? = null,
    private val demoDataStore: DemoDataStore? = null,
    private val transactionSplitDao: TransactionSplitDao? = null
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

    /**
     * Map of transactionId -> LinkedTransactionSummary for all transactions with links.
     * Fast O(1) in-memory lookup used across lists, cards, and analytics.
     */
    fun observeLinkedSummaryMap(): Flow<Map<Long, LinkedTransactionSummary>> = withDemoBranch(
        demoFlow = { demoDataStore!!.observeLinkedSummaryMap() },
        realFlow = {
            transactionLinkDao.getAllLinks().map { links ->
                val summaryMap = mutableMapOf<Long, LinkedTransactionSummary>()
                for (link in links) {
                    val expenseSummary = summaryMap.getOrPut(link.expenseId) {
                        LinkedTransactionSummary(link.expenseId)
                    }
                    summaryMap[link.expenseId] = expenseSummary.copy(
                        totalExpenseOffset = expenseSummary.totalExpenseOffset + link.expenseAmount,
                        linkCount = expenseSummary.linkCount + 1
                    )

                    val incomeSummary = summaryMap.getOrPut(link.incomeId) {
                        LinkedTransactionSummary(link.incomeId)
                    }
                    summaryMap[link.incomeId] = incomeSummary.copy(
                        totalIncomeOffset = incomeSummary.totalIncomeOffset + link.incomeAmount,
                        linkCount = incomeSummary.linkCount + 1
                    )
                }
                summaryMap
            }.distinctUntilChanged()
        }
    )

    private fun legacyObserveLinkedSummaryMap(): Flow<Map<Long, LinkedTransactionSummary>> =
        transactionLinkDao.getAllLinks().map { links ->
            val summaryMap = mutableMapOf<Long, LinkedTransactionSummary>()
            for (link in links) {
                val expenseSummary = summaryMap.getOrPut(link.expenseId) {
                    LinkedTransactionSummary(link.expenseId)
                }
                summaryMap[link.expenseId] = expenseSummary.copy(
                    totalExpenseOffset = expenseSummary.totalExpenseOffset + link.expenseAmount,
                    linkCount = expenseSummary.linkCount + 1
                )

                val incomeSummary = summaryMap.getOrPut(link.incomeId) {
                    LinkedTransactionSummary(link.incomeId)
                }
                summaryMap[link.incomeId] = incomeSummary.copy(
                    totalIncomeOffset = incomeSummary.totalIncomeOffset + link.incomeAmount,
                    linkCount = incomeSummary.linkCount + 1
                )
            }
            summaryMap
        }.distinctUntilChanged()

    /**
     * Observes the summary for a single transaction.
     */
    fun observeSummaryForTransaction(transactionId: Long): Flow<LinkedTransactionSummary?> = withDemoBranch(
        demoFlow = { demoDataStore!!.observeSummaryForTransaction(transactionId) },
        realFlow = { observeLinkedSummaryMap().map { it[transactionId] } }
    )

    /**
     * Observes the detailed list of [LinkedItem]s for a given transaction.
     * If [isExpense] is true, queries links by expenseId and loads counterpart income transactions.
     * Otherwise queries links by incomeId and loads counterpart expense transactions.
     */
    fun observeDetailLinks(transactionId: Long, isExpense: Boolean): Flow<List<LinkedItem>> {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return combine(demoDataStore.links, demoDataStore.transactions) { linksList, txnsList ->
                val relevant = linksList.filter { if (isExpense) it.expenseId == transactionId else it.incomeId == transactionId }
                relevant.mapNotNull { link ->
                    val counterpartId = if (isExpense) link.incomeId else link.expenseId
                    val counterpart = txnsList.firstOrNull { it.id == counterpartId } ?: return@mapNotNull null
                    LinkedItem(
                        linkId = link.id,
                        linkedTransaction = counterpart,
                        linkAmount = if (isExpense) link.expenseAmount else link.incomeAmount,
                        counterAmount = if (isExpense) link.incomeAmount else link.expenseAmount,
                        createdAt = link.createdAt
                    )
                }
            }
        }
        val rawLinksFlow = if (isExpense) {
            transactionLinkDao.getLinksForExpense(transactionId)
        } else {
            transactionLinkDao.getLinksForIncome(transactionId)
        }
        val counterpartMapFlow = combine(
            rawLinksFlow,
            transactionDao.observeTransactionMutationSignal().distinctUntilChanged()
        ) { links, _ ->
            val counterpartIds = links.map { if (isExpense) it.incomeId else it.expenseId }.distinct()
            if (counterpartIds.isEmpty()) emptyMap()
            else transactionDao.loadTransactionsByIdsSafely(counterpartIds)
                .filterNot { it.isDeleted }
                .associateBy { it.id }
        }.flowOn(Dispatchers.IO)

        return combine(rawLinksFlow, counterpartMapFlow) { links, txMap ->
            links.mapNotNull { link ->
                val counterpartId = if (isExpense) link.incomeId else link.expenseId
                val counterpartTx = txMap[counterpartId] ?: return@mapNotNull null
                val linkAmount = if (isExpense) link.expenseAmount else link.incomeAmount
                val counterAmount = if (isExpense) link.incomeAmount else link.expenseAmount
                LinkedItem(
                    linkId = link.id,
                    linkedTransaction = counterpartTx,
                    linkAmount = linkAmount,
                    counterAmount = counterAmount,
                    createdAt = link.createdAt
                )
            }
        }
    }

    /**
     * Observes candidate transactions to link with [currentTransaction].
     * If [showPast] is false, only candidates with dateTime >= currentTransaction.dateTime are returned.
     * If [showPast] is true, all candidates are returned.
     * Excludes already-linked transactions and deleted transactions.
     */
    fun observeCandidates(
        currentTransaction: TransactionEntity,
        showPast: Boolean,
        query: String = ""
    ): Flow<List<TransactionEntity>> {
        val isExpense = currentTransaction.transactionType == TransactionType.EXPENSE ||
            currentTransaction.transactionType == TransactionType.CREDIT
        val dmm = demoModeManager
        if (dmm != null && demoDataStore != null) {
            return dmm.isDemoModeActive.flatMapLatest { isDemo ->
                if (isDemo) {
                    combine(demoDataStore.links, demoDataStore.transactions) { allLinks, allTxns ->
                        filterLinkCandidates(
                            currentTransaction = currentTransaction,
                            isExpense = isExpense,
                            existingLinks = allLinks.filter {
                                if (isExpense) it.expenseId == currentTransaction.id
                                else it.incomeId == currentTransaction.id
                            },
                            allTxns = allTxns.filter { it.duplicateOfId == null },
                            allLinks = allLinks,
                            showPast = showPast,
                            query = query
                        )
                    }
                } else {
                    observeCandidatesFromDao(currentTransaction, isExpense, showPast, query)
                }
            }
        }
        return observeCandidatesFromDao(currentTransaction, isExpense, showPast, query)
    }

    private fun observeCandidatesFromDao(
        currentTransaction: TransactionEntity,
        isExpense: Boolean,
        showPast: Boolean,
        query: String
    ): Flow<List<TransactionEntity>> {
        val rawLinksFlow = if (isExpense) {
            transactionLinkDao.getLinksForExpense(currentTransaction.id)
        } else {
            transactionLinkDao.getLinksForIncome(currentTransaction.id)
        }
        val allTxnsFlow = transactionDao.observeTransactionMutationSignal()
            .distinctUntilChanged()
            .conflate()
            .mapLatest { transactionDao.getAllTransactionsChunked() }
            .flowOn(Dispatchers.IO)

        return combine(rawLinksFlow, allTxnsFlow, transactionLinkDao.getAllLinks()) { existingLinks, allTxns, allLinks ->
            filterLinkCandidates(
                currentTransaction = currentTransaction,
                isExpense = isExpense,
                existingLinks = existingLinks,
                allTxns = allTxns,
                allLinks = allLinks,
                showPast = showPast,
                query = query
            )
        }
    }

    private fun filterLinkCandidates(
        currentTransaction: TransactionEntity,
        isExpense: Boolean,
        existingLinks: List<TransactionLinkEntity>,
        allTxns: List<TransactionEntity>,
        allLinks: List<TransactionLinkEntity>,
        showPast: Boolean,
        query: String
    ): List<TransactionEntity> {
        val alreadyLinkedIds = if (isExpense) {
            existingLinks.mapTo(HashSet()) { it.incomeId }
        } else {
            existingLinks.mapTo(HashSet()) { it.expenseId }
        }
        alreadyLinkedIds.add(currentTransaction.id)

        val allocatedMap = mutableMapOf<Long, BigDecimal>()
        for (l in allLinks) {
            if (isExpense) {
                val acc = allocatedMap.getOrDefault(l.incomeId, BigDecimal.ZERO)
                allocatedMap[l.incomeId] = acc + l.incomeAmount
            } else {
                val acc = allocatedMap.getOrDefault(l.expenseId, BigDecimal.ZERO)
                allocatedMap[l.expenseId] = acc + l.expenseAmount
            }
        }

        return allTxns.filter { candidate ->
            if (candidate.isDeleted) return@filter false
            if (candidate.id in alreadyLinkedIds) return@filter false

            val typeMatches = if (isExpense) {
                candidate.transactionType == TransactionType.INCOME
            } else {
                candidate.transactionType == TransactionType.EXPENSE ||
                    candidate.transactionType == TransactionType.CREDIT
            }
            if (!typeMatches) return@filter false

            val allocated = allocatedMap[candidate.id] ?: BigDecimal.ZERO
            if (candidate.amount - allocated <= BigDecimal.ZERO) return@filter false

            if (showPast) {
                if (candidate.dateTime >= currentTransaction.dateTime) {
                    return@filter false
                }
            } else {
                if (candidate.dateTime < currentTransaction.dateTime) {
                    return@filter false
                }
            }

            if (query.isNotBlank()) {
                val q = query.trim().lowercase()
                val matches = candidate.merchantName.lowercase().contains(q) ||
                    (candidate.description?.lowercase()?.contains(q) == true) ||
                    candidate.amount.toPlainString().contains(q) ||
                    candidate.category.lowercase().contains(q)
                if (!matches) return@filter false
            }

            true
        }
    }

    /**
     * Computes suggested link amounts for [currentTransaction] and [candidate]
     * based on their actual remaining unlinked amounts, preventing double-allocation.
     * Returns Pair(expenseAmount, incomeAmount).
     */
    suspend fun calculateSuggestedAmounts(
        currentTransaction: TransactionEntity,
        candidate: TransactionEntity
    ): Pair<BigDecimal, BigDecimal> {
        val isCurrentExpense = currentTransaction.transactionType == TransactionType.EXPENSE ||
            currentTransaction.transactionType == TransactionType.CREDIT

        val expenseTx = if (isCurrentExpense) currentTransaction else candidate
        val incomeTx = if (isCurrentExpense) candidate else currentTransaction

        val isDemo = demoModeManager?.isDemoActive == true && demoDataStore != null
        val expenseLinks = if (isDemo) demoDataStore!!.links.value.filter { it.expenseId == expenseTx.id }
            else transactionLinkDao.getLinksForExpenseSync(expenseTx.id)
        val incomeLinks = if (isDemo) demoDataStore!!.links.value.filter { it.incomeId == incomeTx.id }
            else transactionLinkDao.getLinksForIncomeSync(incomeTx.id)

        val alreadyAllocatedExpense = expenseLinks.fold(BigDecimal.ZERO) { acc, l -> acc + l.expenseAmount }
        val alreadyAllocatedIncome = incomeLinks.fold(BigDecimal.ZERO) { acc, l -> acc + l.incomeAmount }

        val remainingExpense = (expenseTx.amount - alreadyAllocatedExpense).coerceAtLeast(BigDecimal.ZERO)
        val remainingIncome = (incomeTx.amount - alreadyAllocatedIncome).coerceAtLeast(BigDecimal.ZERO)

        val sameCurrency = expenseTx.currency.equals(incomeTx.currency, ignoreCase = true)
        return if (sameCurrency) {
            val amount = remainingExpense.min(remainingIncome)
            Pair(amount, amount)
        } else {
            val convertedIncomeInExpenseCurrency = currencyConversionService.convertAmount(
                remainingIncome,
                incomeTx.currency,
                expenseTx.currency
            )
            val suggestedExpenseAmount = remainingExpense.min(convertedIncomeInExpenseCurrency)
            val convertedExpenseInIncomeCurrency = currencyConversionService.convertAmount(
                remainingExpense,
                expenseTx.currency,
                incomeTx.currency
            )
            val suggestedIncomeAmount = remainingIncome.min(convertedExpenseInIncomeCurrency)
            Pair(suggestedExpenseAmount, suggestedIncomeAmount)
        }
    }

    internal suspend fun adjustSplitsProportionally(
        transactionId: Long,
        oldEffectiveAmount: BigDecimal,
        newEffectiveAmount: BigDecimal
    ) {
        val splitDao = transactionSplitDao ?: return
        val currentSplits = splitDao.getSplitsForTransactionSync(transactionId)
        if (currentSplits.isEmpty()) return

        val currentTotal = currentSplits.fold(BigDecimal.ZERO) { acc, s -> acc + s.amount }
        if (oldEffectiveAmount.compareTo(newEffectiveAmount) == 0 && currentTotal.compareTo(newEffectiveAmount) == 0) {
            return
        }

        val targetTotal = newEffectiveAmount.coerceAtLeast(BigDecimal.ZERO)
        val adjustedSplits = if (targetTotal <= BigDecimal.ZERO) {
            currentSplits.map { it.copy(amount = BigDecimal.ZERO) }
        } else if (currentTotal <= BigDecimal.ZERO || oldEffectiveAmount <= BigDecimal.ZERO) {
            val count = currentSplits.size
            val base = targetTotal.divide(BigDecimal(count), 2, java.math.RoundingMode.DOWN)
            val remainder = targetTotal - (base * BigDecimal(count))
            currentSplits.mapIndexed { idx, s ->
                val amt = if (idx == 0) base + remainder else base
                s.copy(amount = amt)
            }
        } else {
            val scaleFactor = targetTotal.divide(currentTotal, 8, java.math.RoundingMode.HALF_UP)
            val scaled = currentSplits.map { split ->
                val newAmt = split.amount.multiply(scaleFactor).setScale(2, java.math.RoundingMode.HALF_UP)
                split.copy(amount = newAmt)
            }
            val scaledSum = scaled.fold(BigDecimal.ZERO) { acc, s -> acc + s.amount }
            val diff = targetTotal - scaledSum
            if (diff.compareTo(BigDecimal.ZERO) != 0) {
                val maxSplitIdx = scaled.indices.maxByOrNull { scaled[it].amount } ?: 0
                scaled.mapIndexed { idx, split ->
                    if (idx == maxSplitIdx) {
                        split.copy(amount = (split.amount + diff).coerceAtLeast(BigDecimal.ZERO))
                    } else {
                        split
                    }
                }
            } else {
                scaled
            }
        }

        splitDao.deleteSplitsForTransaction(transactionId)
        splitDao.insertSplits(adjustedSplits)
    }

    /**
     * Creates a new link between an expense and an income transaction.
     * Validates and clamps amounts so neither transaction can be over-allocated.
     * Proportionally scales any category splits on either transaction.
     */
    suspend fun linkTransactions(
        expenseId: Long,
        incomeId: Long,
        expenseAmount: BigDecimal,
        incomeAmount: BigDecimal
    ) {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            val allTxns = demoDataStore.transactions.value
            val expenseTx = allTxns.firstOrNull { it.id == expenseId } ?: return
            val incomeTx = allTxns.firstOrNull { it.id == incomeId } ?: return
            val alreadyExp = demoDataStore.links.value.filter { it.expenseId == expenseId }
                .fold(BigDecimal.ZERO) { acc, l -> acc + l.expenseAmount }
            val alreadyInc = demoDataStore.links.value.filter { it.incomeId == incomeId }
                .fold(BigDecimal.ZERO) { acc, l -> acc + l.incomeAmount }
            val remExp = (expenseTx.amount - alreadyExp).coerceAtLeast(BigDecimal.ZERO)
            val remInc = (incomeTx.amount - alreadyInc).coerceAtLeast(BigDecimal.ZERO)
            val (clampedExp, clampedInc) = if (expenseTx.currency.equals(incomeTx.currency, ignoreCase = true)) {
                val c = expenseAmount.min(remExp.min(remInc)).coerceAtLeast(BigDecimal.ZERO)
                c to c
            } else {
                expenseAmount.min(remExp).coerceAtLeast(BigDecimal.ZERO) to incomeAmount.min(remInc).coerceAtLeast(BigDecimal.ZERO)
            }
            if (clampedExp > BigDecimal.ZERO && clampedInc > BigDecimal.ZERO) {
                demoDataStore.addLink(
                    TransactionLinkEntity(
                        expenseId = expenseId,
                        incomeId = incomeId,
                        expenseAmount = clampedExp,
                        incomeAmount = clampedInc,
                        createdAt = LocalDateTime.now()
                    )
                )
            }
            return
        }
        val expenseTx = transactionDao.getTransactionById(expenseId) ?: return
        val incomeTx = transactionDao.getTransactionById(incomeId) ?: return

        val expenseLinks = transactionLinkDao.getLinksForExpenseSync(expenseId)
        val incomeLinks = transactionLinkDao.getLinksForIncomeSync(incomeId)

        val alreadyAllocatedExpense = expenseLinks.fold(BigDecimal.ZERO) { acc, l -> acc + l.expenseAmount }
        val alreadyAllocatedIncome = incomeLinks.fold(BigDecimal.ZERO) { acc, l -> acc + l.incomeAmount }

        val remainingExpense = (expenseTx.amount - alreadyAllocatedExpense).coerceAtLeast(BigDecimal.ZERO)
        val remainingIncome = (incomeTx.amount - alreadyAllocatedIncome).coerceAtLeast(BigDecimal.ZERO)

        val sameCurrency = expenseTx.currency.equals(incomeTx.currency, ignoreCase = true)
        val (clampedExpense, clampedIncome) = if (sameCurrency) {
            val maxLinkable = remainingExpense.min(remainingIncome)
            val clamped = expenseAmount.min(maxLinkable).coerceAtLeast(BigDecimal.ZERO)
            Pair(clamped, clamped)
        } else {
            val clampedExp = expenseAmount.min(remainingExpense).coerceAtLeast(BigDecimal.ZERO)
            val clampedInc = incomeAmount.min(remainingIncome).coerceAtLeast(BigDecimal.ZERO)
            Pair(clampedExp, clampedInc)
        }

        if (clampedExpense <= BigDecimal.ZERO || clampedIncome <= BigDecimal.ZERO) {
            return
        }

        // Adjust splits for expense transaction if present
        val oldExpEff = (expenseTx.amount - alreadyAllocatedExpense).coerceAtLeast(BigDecimal.ZERO)
        val newExpEff = (expenseTx.amount - (alreadyAllocatedExpense + clampedExpense)).coerceAtLeast(BigDecimal.ZERO)
        adjustSplitsProportionally(expenseId, oldExpEff, newExpEff)

        // Adjust splits for income transaction if present
        val oldIncEff = (incomeTx.amount - alreadyAllocatedIncome).coerceAtLeast(BigDecimal.ZERO)
        val newIncEff = (incomeTx.amount - (alreadyAllocatedIncome + clampedIncome)).coerceAtLeast(BigDecimal.ZERO)
        adjustSplitsProportionally(incomeId, oldIncEff, newIncEff)

        val link = TransactionLinkEntity(
            expenseId = expenseId,
            incomeId = incomeId,
            expenseAmount = clampedExpense,
            incomeAmount = clampedIncome,
            createdAt = LocalDateTime.now()
        )
        transactionLinkDao.insertLink(link)
    }

    /**
     * Unlinks by link ID and proportionally scales splits back up.
     */
    suspend fun unlink(linkId: Long) {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            demoDataStore.removeLink(linkId)
            return
        }
        val link = transactionLinkDao.getLinkByIdSync(linkId)
        if (link != null) {
            val expenseTx = transactionDao.getTransactionById(link.expenseId)
            val incomeTx = transactionDao.getTransactionById(link.incomeId)

            if (expenseTx != null) {
                val expenseLinks = transactionLinkDao.getLinksForExpenseSync(link.expenseId)
                val oldOffset = expenseLinks.fold(BigDecimal.ZERO) { acc, l -> acc + l.expenseAmount }
                val newOffset = (oldOffset - link.expenseAmount).coerceAtLeast(BigDecimal.ZERO)
                val oldEff = (expenseTx.amount - oldOffset).coerceAtLeast(BigDecimal.ZERO)
                val newEff = (expenseTx.amount - newOffset).coerceAtLeast(BigDecimal.ZERO)
                adjustSplitsProportionally(link.expenseId, oldEff, newEff)
            }

            if (incomeTx != null) {
                val incomeLinks = transactionLinkDao.getLinksForIncomeSync(link.incomeId)
                val oldOffset = incomeLinks.fold(BigDecimal.ZERO) { acc, l -> acc + l.incomeAmount }
                val newOffset = (oldOffset - link.incomeAmount).coerceAtLeast(BigDecimal.ZERO)
                val oldEff = (incomeTx.amount - oldOffset).coerceAtLeast(BigDecimal.ZERO)
                val newEff = (incomeTx.amount - newOffset).coerceAtLeast(BigDecimal.ZERO)
                adjustSplitsProportionally(link.incomeId, oldEff, newEff)
            }

            transactionLinkDao.deleteLinkById(linkId)
        } else {
            transactionLinkDao.deleteLinkById(linkId)
        }
    }

    /**
     * Unlinks by transaction pair and proportionally scales splits back up.
     */
    suspend fun unlinkPair(expenseId: Long, incomeId: Long) {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            val match = demoDataStore.links.value.firstOrNull { it.expenseId == expenseId && it.incomeId == incomeId }
            if (match != null) demoDataStore.removeLink(match.id)
            return
        }
        val expenseLinks = transactionLinkDao.getLinksForExpenseSync(expenseId)
        val matchingLink = expenseLinks.firstOrNull { it.incomeId == incomeId }
        if (matchingLink != null) {
            unlink(matchingLink.id)
        } else {
            transactionLinkDao.unlink(expenseId, incomeId)
        }
    }
}