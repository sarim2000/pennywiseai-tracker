@file:OptIn(ExperimentalCoroutinesApi::class)

package com.pennywiseai.tracker.data.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import com.pennywiseai.tracker.data.demo.DemoModeManager
import com.pennywiseai.tracker.data.demo.DemoDataStore

import com.pennywiseai.tracker.data.database.entity.currentNameFor
import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.dao.TransactionSplitDao
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionWithSplits
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.statement.StatementTransactionEnricher
import com.pennywiseai.tracker.data.manager.TransactionDeduplication
import com.pennywiseai.tracker.data.trip.withTripGroup
import com.pennywiseai.tracker.domain.model.BudgetCycle
import com.pennywiseai.tracker.utils.forTotals
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.min

@Singleton
open class TransactionRepository @Inject constructor(
    private val transactionDao: TransactionDao,
    private val transactionSplitDao: TransactionSplitDao,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val categoryDao: com.pennywiseai.tracker.data.database.dao.CategoryDao,
    private val goalRepository: GoalRepository,
    private val demoModeManager: DemoModeManager? = null,
    private val demoDataStore: DemoDataStore? = null,
    private val tagRepository: TagRepository? = null,
    private val freezePeriodRepository: FreezePeriodRepository? = null
) {
    /** Compatibility constructor for unit tests that omit [tagRepository]. */
    constructor(
        transactionDao: TransactionDao,
        transactionSplitDao: TransactionSplitDao,
        userPreferencesRepository: UserPreferencesRepository,
        categoryDao: com.pennywiseai.tracker.data.database.dao.CategoryDao,
        goalRepository: GoalRepository,
        demoModeManager: DemoModeManager? = null,
        demoDataStore: DemoDataStore? = null
    ) : this(
        transactionDao = transactionDao,
        transactionSplitDao = transactionSplitDao,
        userPreferencesRepository = userPreferencesRepository,
        categoryDao = categoryDao,
        goalRepository = goalRepository,
        demoModeManager = demoModeManager,
        demoDataStore = demoDataStore,
        tagRepository = null,
        freezePeriodRepository = null
    )

    suspend fun isTimestampFrozen(dateTime: LocalDateTime, bypassDemo: Boolean = false): Boolean =
        freezePeriodRepository?.isTimestampFrozen(dateTime, bypassDemo = bypassDemo) == true

    suspend fun isTransactionFrozen(tx: TransactionEntity, bypassDemo: Boolean = false): Boolean =
        tx.isFrozen || isTimestampFrozen(tx.dateTime, bypassDemo = bypassDemo)

    suspend fun setTransactionFrozen(transactionId: Long, frozen: Boolean): Boolean {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            val current = demoDataStore.getTransactionById(transactionId) ?: return false
            if (!frozen && demoDataStore.isTimestampFrozen(current.dateTime)) return false
            demoDataStore.updateTransaction(current.copy(isFrozen = frozen, updatedAt = LocalDateTime.now()))
            return true
        }
        val current = transactionDao.getTransactionById(transactionId) ?: return false
        if (!frozen && isTimestampFrozen(current.dateTime, bypassDemo = true)) return false
        transactionDao.setFrozen(transactionId, frozen, LocalDateTime.now())
        return true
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
    suspend fun getWebhookChanges(start: LocalDateTime, end: LocalDateTime, currency: String, profileId: String) =
        transactionDao.getWebhookChanges(start, end, currency, profileId)

    suspend fun getWebhookCurrencyRemovals(currency: String, profileId: String) =
        transactionDao.getWebhookCurrencyRemovals(currency, profileId)

    fun getWebhookTransactions(start: LocalDateTime, end: LocalDateTime, currency: String) =
        transactionDao.getTransactionsFiltered(start, end, currency, null)

    fun observeTransactionMutationSignal(): Flow<String?> = withDemoBranch(
        demoFlow = { demoDataStore!!.transactions.map { it.size.toString() } },
        realFlow = { transactionDao.observeTransactionMutationSignal() }
    )

    suspend fun getActiveTransactionCount(): Int {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.transactions.value.count { !it.isDeleted && it.duplicateOfId == null }
        }
        return transactionDao.getTransactionCount()
    }

    suspend fun getLatestCategoryForMerchant(merchantName: String): String? {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.transactions.value
                .firstOrNull { !it.isDeleted && it.merchantName.equals(merchantName, ignoreCase = true) && it.category.isNotBlank() }
                ?.category
        }
        return transactionDao.getLatestCategoryForMerchant(merchantName)
    }

    fun getAllTransactions(): Flow<List<TransactionEntity>> = withDemoBranch(
        demoFlow = { demoDataStore!!.transactions.map { it.filter { t -> !t.isDeleted && t.duplicateOfId == null } } },
        realFlow = {
            transactionDao.observeTransactionMutationSignal()
                .distinctUntilChanged()
                .conflate()
                .mapLatest { transactionDao.getAllTransactionsChunked() }
                .flowOn(Dispatchers.IO)
        }
    )
    
    open suspend fun getTransactionById(id: Long, bypassDemo: Boolean): TransactionEntity? {
        if (bypassDemo) {
            return transactionDao.getTransactionById(id)
        }
        return getTransactionById(id)
    }

    open suspend fun getTransactionById(id: Long): TransactionEntity? {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.getTransactionById(id)
        }
        return transactionDao.getTransactionById(id)
    }

    /** See [TransactionDao.getAnyBySmsBetween]. */
    suspend fun getAnyBySmsAround(
        smsBody: String,
        smsSender: String?,
        time: LocalDateTime,
        window: java.time.Duration
    ): TransactionEntity? = transactionDao.getAnyBySmsBetween(
        smsBody, smsSender, time.minus(window), time.plus(window)
    )

    /** The other, live leg of a marked transfer pair; null for any other row. */
    open suspend fun getPairPartner(txn: TransactionEntity): TransactionEntity? {
        val pairId = txn.transferPairId ?: return null
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.transactions.value.firstOrNull {
                it.transferPairId == pairId && it.id != txn.id && !it.isDeleted && it.duplicateOfId == null
            }
        }
        return transactionDao.getLivePairPartner(pairId, txn.id)
    }
    
    fun getTransactionsBetweenDates(
        startDate: LocalDateTime,
        endDate: LocalDateTime
    ): Flow<List<TransactionEntity>> = withDemoBranch(
        demoFlow = {
            demoDataStore!!.transactions.map { list ->
                list.filter { !it.isDeleted && it.duplicateOfId == null && it.dateTime >= startDate && it.dateTime <= endDate }
            }
        },
        realFlow = {
            transactionDao.observeTransactionMutationSignal()
                .distinctUntilChanged()
                .conflate()
                .mapLatest { transactionDao.getTransactionsBetweenDatesChunked(startDate, endDate) }
                .flowOn(Dispatchers.IO)
        }
    )
    
    fun getTransactionsBetweenDates(
        startDate: LocalDate,
        endDate: LocalDate
    ): Flow<List<TransactionEntity>> =
        getTransactionsBetweenDates(
            startDate.atStartOfDay(),
            endDate.atTime(23, 59, 59)
        )

    /**
     * Gets transactions filtered at the database level for better performance.
     * Combines date range, currency, and transaction type filters to reduce memory usage.
     *
     * @param startDate Start of the date range (inclusive)
     * @param endDate End of the date range (inclusive)
     * @param currency Currency code to filter by (e.g., "INR", "USD")
     * @param transactionType Optional transaction type filter (null means all types)
     * @return Flow of filtered transactions
     */
    fun getTransactionsFiltered(
        startDate: LocalDate,
        endDate: LocalDate,
        currency: String,
        transactionType: TransactionType? = null
    ): Flow<List<TransactionEntity>> = withDemoBranch(
        demoFlow = {
            demoDataStore!!.transactions.map { list ->
                val start = startDate.atStartOfDay()
                val end = endDate.atTime(23, 59, 59)
                list.filter { !it.isDeleted &&
                    it.duplicateOfId == null &&
                    it.dateTime in start..end &&
                    it.currency.equals(currency, ignoreCase = true) &&
                    (transactionType == null || it.transactionType == transactionType)
                }
            }
        },
        realFlow = {
            transactionDao.getTransactionsFiltered(
                startDate.atStartOfDay(),
                endDate.atTime(23, 59, 59),
                currency,
                transactionType
            )
        }
    )
    
    fun getTransactionsByType(type: TransactionType): Flow<List<TransactionEntity>> = withDemoBranch(
        demoFlow = { demoDataStore!!.transactions.map { it.filter { t -> !t.isDeleted && t.duplicateOfId == null && t.transactionType == type } } },
        realFlow = { transactionDao.getTransactionsByType(type) }
    )
    
    fun getTransactionsByCategory(category: String): Flow<List<TransactionEntity>> = withDemoBranch(
        demoFlow = { demoDataStore!!.transactions.map { it.filter { t -> !t.isDeleted && t.duplicateOfId == null && t.category == category } } },
        realFlow = { transactionDao.getTransactionsByCategory(category) }
    )
    
    fun searchTransactions(query: String): Flow<List<TransactionEntity>> = withDemoBranch(
        demoFlow = {
            demoDataStore!!.transactions.map { list ->
                list.filter { !it.isDeleted && it.duplicateOfId == null && (
                    it.merchantName.contains(query, ignoreCase = true) ||
                    it.category.contains(query, ignoreCase = true) ||
                    (it.description?.contains(query, ignoreCase = true) == true) ||
                    (it.reference?.contains(query, ignoreCase = true) == true)
                ) }
            }
        },
        realFlow = { transactionDao.searchTransactions(query) }
    )

    fun getAllCurrencies(): Flow<List<String>> = withDemoBranch(
        demoFlow = { demoDataStore!!.transactions.map { list -> list.filter { !it.isDeleted && it.duplicateOfId == null }.map { it.currency }.distinct() } },
        realFlow = { transactionDao.getAllCurrencies() }
    )

    fun getCurrenciesForPeriod(startDate: LocalDateTime, endDate: LocalDateTime): Flow<List<String>> = withDemoBranch(
        demoFlow = {
            demoDataStore!!.transactions.map { list ->
                list.filter { !it.isDeleted && it.duplicateOfId == null && it.dateTime >= startDate && it.dateTime <= endDate }
                    .map { it.currency }
                    .distinct()
            }
        },
        realFlow = { transactionDao.getCurrenciesForPeriod(startDate, endDate) }
    )
    
    fun getAllCategories(): Flow<List<String>> = withDemoBranch(
        demoFlow = { demoDataStore!!.transactions.map { list -> list.filter { !it.isDeleted && it.duplicateOfId == null }.map { it.category }.distinct() } },
        realFlow = { transactionDao.getAllCategories() }
    )

    /**
     * Every category in use, most-used first. Unlimited on purpose: callers
     * filter by transaction type, and a limit applied first could leave only
     * the other type's categories (#968).
     */
    suspend fun getCategoriesByUsage(): List<String> {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.transactions.value.filter { !it.isDeleted && it.duplicateOfId == null }.map { it.category }.distinct()
        }
        return transactionDao.getCategoriesByUsage()
    }

    fun getAllMerchants(): Flow<List<String>> = withDemoBranch(
        demoFlow = { demoDataStore!!.transactions.map { list -> list.filter { !it.isDeleted && it.duplicateOfId == null }.map { it.merchantName }.distinct() } },
        realFlow = { transactionDao.getAllMerchants() }
    )
    
    suspend fun getTotalAmountByTypeAndPeriod(
        type: TransactionType,
        startDate: LocalDateTime,
        endDate: LocalDateTime
    ): Double? = transactionDao.getTotalAmountByTypeAndPeriod(type, startDate, endDate)
    
    suspend fun insertTransaction(
        transaction: TransactionEntity,
        bypassDemo: Boolean = false,
        joinTrip: Boolean = true
    ): Long {
        if (isTimestampFrozen(transaction.dateTime, bypassDemo = bypassDemo)) {
            return -1L
        }
        if (!bypassDemo && demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.insertTransaction(transaction)
        }
        val named = withCurrentCategoryNames(listOf(transaction))
        val row = (if (joinTrip) transactionDao.withTripGroup(named) else named).single()
        return if (joinTrip) transactionDao.insertClearingDanglingGroup(row) else transactionDao.insertTransaction(row)
    }

    suspend fun insertTransactions(transactions: List<TransactionEntity>) {
        val allowed = transactions.filterNot { isTimestampFrozen(it.dateTime, bypassDemo = true) }
        if (allowed.isEmpty()) return
        val rows = transactionDao.withTripGroup(withCurrentCategoryNames(allowed))
        transactionDao.insertAllClearingDanglingGroups(rows)
    }

    /**
     * Auto-categorization speaks in built-in names ("Food & Dining"); if the user
     * renamed that category (#823), new rows get its current name instead.
     */
    private suspend fun withCurrentCategoryNames(transactions: List<TransactionEntity>): List<TransactionEntity> {
        val categories = categoryDao.getAllCategoriesList()
        if (categories.none { it.systemName != null && it.systemName != it.name }) return transactions
        return transactions.map { tx ->
            tx.copy(
                category = categories.currentNameFor(tx.category),
                budgetCategory = tx.budgetCategory?.let { categories.currentNameFor(it) }
            )
        }
    }
    
    /**
     * Every edit goes through here, so a lowered amount also caps the goal
     * contributions taken from this transaction (#914).
     */
    open suspend fun updateTransaction(transaction: TransactionEntity, bypassDemo: Boolean = false) {
        if (!bypassDemo && demoModeManager?.isDemoActive == true && demoDataStore != null) {
            val existing = demoDataStore.getTransactionById(transaction.id)
            if ((existing != null && demoDataStore.isTransactionFrozen(existing)) ||
                demoDataStore.isTimestampFrozen(transaction.dateTime)
            ) {
                return
            }
            demoDataStore.updateTransaction(transaction)
            return
        }
        val existing = transactionDao.getTransactionById(transaction.id)
        if ((existing != null && isTransactionFrozen(existing, bypassDemo = true)) ||
            isTimestampFrozen(transaction.dateTime, bypassDemo = true)
        ) {
            return
        }
        goalRepository.writeAndCap(transaction.id) {
            writeKeepingSplit(transaction)
        }
    }

    /**
     * Writes [transaction] so a split bill (#346) survives a stale copy of the
     * row: whether it's split comes from its loan_shares rows, not the stored
     * total; it stays an expense in its currency, at least its shares; and
     * `lent_shares_total` is written from those same rows.
     */
    private suspend fun writeKeepingSplit(transaction: TransactionEntity) {
        val amounts = transactionDao.getShareAmounts(transaction.id)
        val shares = if (amounts.isEmpty()) null else amounts.fold(java.math.BigDecimal.ZERO, java.math.BigDecimal::add)
        val persisted = if (shares == null) null else transactionDao.getTransactionById(transaction.id)
        val safe = com.pennywiseai.tracker.domain.loan.SplitRules.keepSplitBill(persisted, transaction, shares)
        transactionDao.updateTransaction(safe.copy(lentSharesTotal = shares, updatedAt = LocalDateTime.now()))
    }
    
    open suspend fun deleteTransaction(transaction: TransactionEntity, hardDelete: Boolean, bypassDemo: Boolean) {
        if (isTransactionFrozen(transaction, bypassDemo = bypassDemo)) return
        if (bypassDemo) {
            val persisted = transactionDao.getTransactionById(transaction.id)
            if (persisted != null && isTransactionFrozen(persisted, bypassDemo = true)) return
            if (hardDelete) {
                transactionDao.deleteTransaction(transaction)
            } else {
                transactionDao.softDeleteTransaction(transaction.id)
            }
            return
        }
        deleteTransaction(transaction, hardDelete)
    }

    open suspend fun deleteTransaction(transaction: TransactionEntity, hardDelete: Boolean = false) {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            val current = demoDataStore.getTransactionById(transaction.id) ?: transaction
            if (demoDataStore.isTransactionFrozen(current)) return
            demoDataStore.deleteTransaction(transaction.id)
            return
        }
        val persisted = transactionDao.getTransactionById(transaction.id) ?: transaction
        if (isTransactionFrozen(persisted, bypassDemo = true)) return
        if (hardDelete) {
            transactionDao.deleteTransaction(transaction)
        } else {
            transactionDao.softDeleteTransaction(transaction.id)
        }
    }

    suspend fun deleteTransactionById(id: Long, hardDelete: Boolean = false, bypassDemo: Boolean = false) {
        if (!bypassDemo && demoModeManager?.isDemoActive == true && demoDataStore != null) {
            val current = demoDataStore.getTransactionById(id)
            if (current != null && demoDataStore.isTransactionFrozen(current)) return
            demoDataStore.deleteTransaction(id)
            return
        }
        val current = transactionDao.getTransactionById(id)
        if (current != null && isTransactionFrozen(current, bypassDemo = true)) return
        if (hardDelete) {
            transactionDao.deleteTransactionById(id)
        } else {
            transactionDao.softDeleteTransaction(id)
        }
    }

    /** @return the number of rows actually removed. */
    suspend fun deleteAllTransactions(): Int =
        transactionDao.deleteAllTransactions()

    /** See [TransactionDao.observeAllTransactionCount]. */
    fun observeAllTransactionCount(): Flow<Int> =
        transactionDao.observeAllTransactionCount()

    /** See [TransactionDao.observeActiveTransactionCount]. */
    fun observeActiveTransactionCount(): Flow<Int> =
        transactionDao.observeActiveTransactionCount()

    /** See [TransactionDao.countAllTransactions]. */
    suspend fun countAllTransactions(): Int =
        transactionDao.countAllTransactions()

    /** See [TransactionDao.deleteRebuildableSmsTransactionsAndRepair]. */
    suspend fun deleteRebuildableSmsTransactions(from: LocalDateTime) =
        transactionDao.deleteRebuildableSmsTransactionsAndRepair(
            com.pennywiseai.tracker.receiver.BankNotificationConfig.notificationAliases.toList(),
            from
        )

    /** See [TransactionDao.getTransactionByAmountAndDateIncludingDeleted]. */
    suspend fun getTransactionByAmountAndDateIncludingDeleted(
        amount: BigDecimal,
        dateStart: LocalDateTime,
        dateEnd: LocalDateTime
    ): List<TransactionEntity> =
        transactionDao.getTransactionByAmountAndDateIncludingDeleted(amount, dateStart, dateEnd)

    // Helper method to check if transaction exists by hash
    suspend fun getTransactionByHash(transactionHash: String): TransactionEntity? =
        transactionDao.getTransactionByHash(transactionHash)

    /** A soft-deleted transaction from the same raw SMS, if any (#703). */
    suspend fun getDeletedBySms(smsBody: String, smsSender: String?): TransactionEntity? =
        transactionDao.getDeletedBySms(smsBody, smsSender)

    /** See [TransactionDao.getAnyBySms]. */
    suspend fun getAnyBySms(smsBody: String, smsSender: String?): TransactionEntity? =
        transactionDao.getAnyBySms(smsBody, smsSender)

    suspend fun getMatchingSmsInWindow(
        smsBody: String,
        smsSender: String?,
        startDate: LocalDateTime,
        endDate: LocalDateTime
    ): List<TransactionEntity> =
        transactionDao.getMatchingSmsInWindow(smsBody, smsSender, startDate, endDate)

    fun observeDuplicateCounts(): Flow<Map<Long, Int>> = withDemoBranch(
        demoFlow = {
            demoDataStore!!.transactions.map { list ->
                list.filter { !it.isDeleted && it.duplicateOfId != null }
                    .groupingBy { it.duplicateOfId!! }
                    .eachCount()
            }
        },
        realFlow = {
            transactionDao.observeDuplicateCounts().map { rows ->
                rows.associate { it.winnerId to it.duplicateCount }
            }
        }
    )

    fun observeDuplicatesForTransaction(winnerId: Long): Flow<List<TransactionEntity>> = withDemoBranch(
        demoFlow = {
            demoDataStore!!.transactions.map { list ->
                list.filter { !it.isDeleted && it.duplicateOfId == winnerId }
                    .sortedWith(compareBy<TransactionEntity> { it.dateTime }.thenBy { it.id })
            }
        },
        realFlow = { transactionDao.observeDuplicatesForTransaction(winnerId) }
    )

    suspend fun getDuplicatesForTransaction(winnerId: Long): List<TransactionEntity> {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.transactions.value
                .filter { !it.isDeleted && it.duplicateOfId == winnerId }
                .sortedWith(compareBy<TransactionEntity> { it.dateTime }.thenBy { it.id })
        }
        return transactionDao.getDuplicatesForTransaction(winnerId)
    }

    suspend fun getDuplicateSendersForWinner(winnerId: Long): List<String?> =
        transactionDao.getDuplicateSendersForWinner(winnerId)

    suspend fun softDeleteDuplicatesForWinner(winnerId: Long) =
        transactionDao.softDeleteDuplicatesForWinner(winnerId)

    suspend fun reassignDuplicatesOwner(oldWinnerId: Long, newWinnerId: Long) =
        transactionDao.reassignDuplicatesOwner(oldWinnerId, newWinnerId)

    data class DuplicatePromotionResult(
        val oldWinner: TransactionEntity,
        val newWinner: TransactionEntity
    )

    suspend fun promoteDuplicateToWinner(duplicateId: Long): DuplicatePromotionResult? {
        val now = LocalDateTime.now()
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            val duplicate = demoDataStore.getTransactionById(duplicateId) ?: return null
            val oldWinnerId = duplicate.duplicateOfId ?: return null
            val oldWinner = demoDataStore.getTransactionById(oldWinnerId) ?: return null
            if (demoDataStore.isTransactionFrozen(duplicate) || demoDataStore.isTransactionFrozen(oldWinner)) {
                return null
            }
            val promoted = duplicate.copy(duplicateOfId = null, updatedAt = now)
            val demoted = oldWinner.copy(duplicateOfId = duplicateId, updatedAt = now)
            demoDataStore.updateTransaction(promoted)
            demoDataStore.updateTransaction(demoted)
            demoDataStore.transactions.value
                .filter { !it.isDeleted && it.duplicateOfId == oldWinnerId && it.id != duplicateId }
                .forEach { sibling ->
                    if (!demoDataStore.isTransactionFrozen(sibling)) {
                        demoDataStore.updateTransaction(sibling.copy(duplicateOfId = duplicateId, updatedAt = now))
                    }
                }
            return DuplicatePromotionResult(oldWinner = oldWinner, newWinner = promoted)
        }
        val duplicate = transactionDao.getTransactionById(duplicateId) ?: return null
        val oldWinnerId = duplicate.duplicateOfId ?: return null
        val oldWinner = transactionDao.getTransactionById(oldWinnerId) ?: return null
        if (isTransactionFrozen(duplicate, bypassDemo = true) || isTransactionFrozen(oldWinner, bypassDemo = true)) {
            return null
        }
        transactionDao.promoteDuplicateToWinnerInDb(oldWinnerId, duplicateId, now)
        val promoted = transactionDao.getTransactionById(duplicateId)
            ?: duplicate.copy(duplicateOfId = null, updatedAt = now)
        return DuplicatePromotionResult(oldWinner = oldWinner, newWinner = promoted)
    }

    suspend fun unlinkDuplicateToRealTransaction(duplicateId: Long): TransactionEntity? {
        val now = LocalDateTime.now()
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            val duplicate = demoDataStore.getTransactionById(duplicateId) ?: return null
            if (duplicate.duplicateOfId == null || demoDataStore.isTransactionFrozen(duplicate)) return null
            val unlinked = duplicate.copy(duplicateOfId = null, updatedAt = now)
            demoDataStore.updateTransaction(unlinked)
            return unlinked
        }
        val duplicate = transactionDao.getTransactionById(duplicateId) ?: return null
        if (duplicate.duplicateOfId == null || isTransactionFrozen(duplicate, bypassDemo = true)) return null
        transactionDao.updateDuplicateOfId(duplicateId, null, now)
        return transactionDao.getTransactionById(duplicateId)
            ?: duplicate.copy(duplicateOfId = null, updatedAt = now)
    }

    suspend fun mergeTransactionAsDuplicate(mainId: Long, chosenWinnerId: Long): TransactionEntity? {
        if (mainId == chosenWinnerId) return null
        val now = LocalDateTime.now()
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            val main = demoDataStore.getTransactionById(mainId) ?: return null
            val chosen = demoDataStore.getTransactionById(chosenWinnerId) ?: return null
            if (main.isDeleted || chosen.isDeleted || main.duplicateOfId != null || chosen.duplicateOfId != null) {
                return null
            }
            if (demoDataStore.isTransactionFrozen(main) || demoDataStore.isTransactionFrozen(chosen)) {
                return null
            }
            demoDataStore.transactions.value
                .filter { !it.isDeleted && it.duplicateOfId == chosenWinnerId && it.id != mainId }
                .forEach { sibling ->
                    if (!demoDataStore.isTransactionFrozen(sibling)) {
                        demoDataStore.updateTransaction(sibling.copy(duplicateOfId = mainId, updatedAt = now))
                    }
                }
            demoDataStore.updateTransaction(chosen.copy(duplicateOfId = mainId, updatedAt = now))
            return chosen
        }
        val main = transactionDao.getTransactionById(mainId) ?: return null
        val chosen = transactionDao.getTransactionById(chosenWinnerId) ?: return null
        if (main.isDeleted || chosen.isDeleted || main.duplicateOfId != null || chosen.duplicateOfId != null) {
            return null
        }
        if (isTransactionFrozen(main, bypassDemo = true) || isTransactionFrozen(chosen, bypassDemo = true)) {
            return null
        }
        transactionDao.mergeAsDuplicateInDb(mainId = mainId, chosenId = chosenWinnerId, now = now)
        return chosen
    }

    suspend fun demoteWinnerToNewWinner(oldWinnerId: Long, newWinnerId: Long) {
        if (oldWinnerId == newWinnerId) return
        val now = LocalDateTime.now()
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            val oldWinner = demoDataStore.getTransactionById(oldWinnerId) ?: return
            if (demoDataStore.isTransactionFrozen(oldWinner)) return
            demoDataStore.updateTransaction(oldWinner.copy(duplicateOfId = newWinnerId, updatedAt = now))
            demoDataStore.transactions.value
                .filter { !it.isDeleted && it.duplicateOfId == oldWinnerId && it.id != newWinnerId }
                .forEach { sibling ->
                    if (!demoDataStore.isTransactionFrozen(sibling)) {
                        demoDataStore.updateTransaction(sibling.copy(duplicateOfId = newWinnerId, updatedAt = now))
                    }
                }
            return
        }
        val oldWinner = transactionDao.getTransactionById(oldWinnerId) ?: return
        if (isTransactionFrozen(oldWinner, bypassDemo = true)) return
        transactionDao.promoteDuplicateToWinnerInDb(
            oldWinnerId = oldWinnerId,
            newWinnerId = newWinnerId,
            now = now
        )
    }

    suspend fun hasClusterChannelPartner(candidate: TransactionEntity, incomingIsEmail: Boolean): Boolean {
        val allSenders = listOf(candidate.smsSender) + transactionDao.getDuplicateSendersForWinner(candidate.id)
        return allSenders.any { sender ->
            com.pennywiseai.tracker.data.manager.EmailChannelTag.isEmailSender(sender) == incomingIsEmail
        }
    }

    /** Drops a stated balance that isn't the account's figure (see BalanceCalculator.statedBalanceOf). */
    suspend fun clearBalanceAfter(id: Long) = transactionDao.clearBalanceAfter(id)

    /** See [TransactionDao.getActiveSmsDuplicateRows]. */
    suspend fun getActiveSmsDuplicateRows(): List<TransactionEntity> =
        transactionDao.getActiveSmsDuplicateRows()

    /**
     * Rewrites a stored row's amount and currency with a fresh read of the same
     * SMS — only for amounts [TransactionDeduplication.isParseArtifact] proves
     * were an older parser's mistake. Only those two columns change, and only if
     * the row still holds the bad amount, so nothing the user saved is lost.
     *
     * Left for the user to review instead:
     *  - split transactions — the splits were sized to the old amount
     *  - a loan-linked row whose currency would change — loan totals sum their
     *    linked rows as one currency (the manual edit path forbids this too)
     *
     * The hash is left alone (it's unique; a soft-deleted duplicate may hold the
     * new one), and account balances aren't shifted: these are historical rows,
     * since re-anchored by the bank's own figures, so a delta now would
     * double-count.
     *
     * @return whether the row was repaired.
     */
    suspend fun correctParsedAmount(stored: TransactionEntity, fresh: TransactionEntity): Boolean {
        if (isTransactionFrozen(stored, bypassDemo = true)) return false
        // The split, loan and goal guards live in the UPDATE itself, so they see
        // the row as it is at write time, not as it was when [stored] was read.
        return goalRepository.writeAndCap(stored.id) {
            transactionDao.repairParsedAmount(
                id = stored.id,
                amount = fresh.amount,
                currency = fresh.currency,
                now = LocalDateTime.now(),
                expectedAmount = stored.amount,
                expectedCurrency = stored.currency
            ) > 0
        }
    }

    /**
     * The subset of [hashes] already present. Chunked under SQLite's 999
     * bind-variable limit (Room does not auto-chunk `IN (:list)`), so a large
     * CSV import can't crash with "too many SQL variables".
     */
    suspend fun getBanksByHash(hashes: List<String>): Map<String, String?> =
        hashes.chunked(900).flatMap { transactionDao.getExistingHashes(it) }.associate { it.hash to it.bankName }

    /**
     * The import content key ([com.pennywiseai.tracker.data.csv.CsvTransactionImporter.contentKey])
     * of every entry dated from [from] to [to], once per entry, deleted ones too.
     */
    suspend fun getImportMatchKeys(from: LocalDateTime, to: LocalDateTime): List<String> =
        transactionDao.getImportMatchRows(from.minusDays(1), to.plusDays(1)).map {
            com.pennywiseai.tracker.data.csv.CsvTransactionImporter.contentKey(
                it.dateTime, it.merchantName, it.amount, it.transactionType, it.currency, it.bankName, it.accountNumber
            )
        }

    /** See [TransactionDao.findRecentExpensesByMerchantAndAmount]. */
    suspend fun findRecentExpensesByMerchantAndAmount(
        merchant: String,
        amount: java.math.BigDecimal,
        since: java.time.LocalDateTime,
        limit: Int = 5,
    ): List<TransactionEntity> =
        transactionDao.findRecentExpensesByMerchantAndAmount(merchant, amount, since, limit)

    suspend fun getTransactionByReference(reference: String): TransactionEntity? =
        transactionDao.getTransactionByReference(reference)

    /** Transactions (deleted included) with any of [hashes], in chunks under SQLite's bound-variable limit. */
    suspend fun getTransactionsByHashes(hashes: List<String>): List<TransactionEntity> =
        hashes.chunked(500).flatMap { transactionDao.getTransactionsByHashes(it) }

    /**
     * Saves or clears reimbursable tracking & reminder metadata. Allowed on frozen transactions
     * since it does not alter balances or accounting totals.
     */
    suspend fun updateReimbursable(
        id: Long,
        amount: java.math.BigDecimal?,
        dueAt: LocalDateTime?,
        remind: Boolean
    ) {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            val existing = demoDataStore.getTransactionById(id) ?: return
            demoDataStore.updateTransaction(
                existing.copy(
                    reimbursableAmount = amount,
                    reimbursableDueAt = dueAt,
                    reimbursableRemind = remind
                )
            )
            return
        }
        transactionDao.updateReimbursable(id, amount, dueAt, remind)
    }

    suspend fun getReimbursableWithReminders(): List<TransactionEntity> {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.transactions.value.filter {
                !it.isDeleted &&
                    it.duplicateOfId == null &&
                    it.transactionType in listOf(TransactionType.EXPENSE, TransactionType.CREDIT) &&
                    it.reimbursableAmount != null &&
                    it.reimbursableDueAt != null &&
                    it.reimbursableRemind
            }
        }
        return transactionDao.getReimbursableWithReminders()
    }

    suspend fun getTransactionsBetweenDatesList(startDate: LocalDateTime, endDate: LocalDateTime): List<TransactionEntity> {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.transactions.value.filter { !it.isDeleted && it.duplicateOfId == null && it.dateTime >= startDate && it.dateTime <= endDate }
        }
        return transactionDao.getTransactionsBetweenDatesList(startDate, endDate)
    }

    suspend fun findStatementMergeCandidate(transaction: TransactionEntity): TransactionEntity? {
        val reference = transaction.reference?.takeIf { it.isNotBlank() } ?: return null
        return transactionDao.getTransactionsByReference(reference)
            .firstOrNull { candidate ->
                StatementTransactionEnricher.isStatementMatch(candidate, transaction)
            }
    }

    suspend fun findPotentialDuplicates(transaction: TransactionEntity): List<TransactionEntity> {
        if (!TransactionDeduplication.hasUpiReference(transaction)) return emptyList()

        return transactionDao.findPotentialDuplicatesByReference(
            reference = transaction.reference.orEmpty(),
            amount = transaction.amount,
            transactionType = transaction.transactionType,
            currency = transaction.currency,
            accountNumber = transaction.accountNumber,
            startDate = transaction.dateTime.minus(TransactionDeduplication.UPI_DUPLICATE_WINDOW),
            endDate = transaction.dateTime.plus(TransactionDeduplication.UPI_DUPLICATE_WINDOW)
        ).filter { candidate ->
            candidate.id != transaction.id &&
                    TransactionDeduplication.isSameUpiTransaction(candidate, transaction)
        }
    }

    suspend fun getTransactionByAmountAndDate(
        amount: BigDecimal,
        dateStart: LocalDateTime,
        dateEnd: LocalDateTime
    ): List<TransactionEntity> =
        transactionDao.getTransactionByAmountAndDate(amount, dateStart, dateEnd)

    /** Duplicate id → the id of the row that stays. */
    suspend fun findGPayDuplicatesForCleanup(): Map<Long, Long> {
        val candidates = transactionDao.findPotentialDuplicatesByReference()
        return TransactionDeduplication.duplicatesToKeepers(candidates)
    }

    /**
     * Soft-deletes an automatically found duplicate, first moving any goal
     * contributions on it to [keeperId] so they aren't lost with it (#914).
     * A duplicate whose split shares (#346) can't move to [keeperId] is kept:
     * deleting it would hide the bill those debts came from.
     * @return whether the duplicate was deleted.
     */
    suspend fun deleteDuplicate(duplicateId: Long, keeperId: Long): Boolean {
        val dup = transactionDao.getTransactionById(duplicateId) ?: return false
        if (isTransactionFrozen(dup, bypassDemo = true)) return false
        if (transactionDao.getShareAmounts(duplicateId).isNotEmpty() &&
            !transactionDao.moveSharesToKeeper(duplicateId, keeperId)
        ) return false
        goalRepository.moveContributions(duplicateId, keeperId)
        deleteTransactionById(duplicateId)
        return true
    }

    /** Restores a deleted row from its snapshot, through the split-bill guard (#346). */
    open suspend fun undoDeleteTransaction(transaction: TransactionEntity) {
        if (isTransactionFrozen(transaction)) return
        writeKeepingSplit(transaction.copy(isDeleted = false))
    }
    
    suspend fun updateCategoryForMerchant(merchantName: String, newCategory: String) {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            val changedIds = mutableListOf<Long>()
            demoDataStore.transactions.value
                .filter { it.merchantName.equals(merchantName, ignoreCase = true) && !it.isDeleted && !demoDataStore.isTransactionFrozen(it) }
                .forEach { tx ->
                    if (!tx.category.equals(newCategory, ignoreCase = true) &&
                        tx.transactionType in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)
                    ) {
                        changedIds += tx.id
                    }
                    demoDataStore.updateTransaction(tx.copy(category = newCategory, updatedAt = LocalDateTime.now()))
                }
            if (changedIds.isNotEmpty()) {
                syncMandatoryCategoryTag(changedIds, newCategory)
            }
            return
        }
        val changedIds = transactionDao.getIdsForMerchantCategoryTagSync(merchantName, newCategory)
        transactionDao.updateCategoryForMerchant(merchantName, newCategory)
        if (changedIds.isNotEmpty()) {
            syncMandatoryCategoryTag(changedIds, newCategory)
        }
    }

    suspend fun updateCategory(transactionId: Long, category: String) {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            val tx = demoDataStore.getTransactionById(transactionId) ?: return
            if (demoDataStore.isTransactionFrozen(tx)) return
            demoDataStore.updateTransaction(tx.copy(category = category, updatedAt = LocalDateTime.now()))
            if (!tx.category.equals(category, ignoreCase = true) &&
                tx.transactionType in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)
            ) {
                syncMandatoryCategoryTag(listOf(transactionId), category)
            }
            return
        }
        val existing = transactionDao.getTransactionById(transactionId)
        if (existing != null && isTransactionFrozen(existing, bypassDemo = true)) return
        transactionDao.updateCategoryById(transactionId, category, LocalDateTime.now())
        if (existing != null &&
            !existing.category.equals(category, ignoreCase = true) &&
            existing.transactionType in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)
        ) {
            syncMandatoryCategoryTag(listOf(transactionId), category)
        }
    }

    /**
     * Ensures [transactionIds] carry the mandatory NEEDS or WANTS tag matching [categoryName],
     * replacing the opposite NEEDS/WANTS tag while preserving all other custom user tags.
     */
    suspend fun syncMandatoryCategoryTag(transactionIds: List<Long>, categoryName: String) {
        if (transactionIds.isEmpty() || tagRepository == null) return
        val category = categoryDao.getCategoryByName(categoryName)
        val seedTag = com.pennywiseai.shared.data.bootstrap.DefaultCategoryData.ALL
            .firstOrNull { it.name.equals(categoryName, ignoreCase = true) }
            ?.defaultTag
        val targetTag = when {
            category?.defaultTag.equals("NEEDS", ignoreCase = true) -> "NEEDS"
            category?.defaultTag.equals("WANTS", ignoreCase = true) -> "WANTS"
            seedTag.equals("NEEDS", ignoreCase = true) -> "NEEDS"
            else -> "WANTS"
        }
        for (id in transactionIds) {
            tagRepository.applyTagChanges(id, add = listOf(targetTag), remove = emptyList())
        }
    }

    /**
     * Removes mandatory NEEDS/WANTS tags (preserving custom tags) when a transaction is no longer EXPENSE/CREDIT.
     */
    suspend fun stripMandatoryBudgetTags(transactionIds: List<Long>) {
        if (transactionIds.isEmpty() || tagRepository == null) return
        for (id in transactionIds) {
            tagRepository.applyTagChanges(id, add = emptyList(), remove = listOf("NEEDS", "WANTS"))
        }
    }

    suspend fun getActiveTransactionsForMerchant(merchantName: String): List<TransactionEntity> {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.transactions.value.filter {
                !it.isDeleted && it.duplicateOfId == null && it.merchantName.equals(merchantName, ignoreCase = true)
            }
        }
        return transactionDao.getActiveTransactionsForMerchant(merchantName)
    }

    /**
     * Counts the row out of (or back into) totals. Only the flag is written: a
     * whole-row update from a stale copy could undo a category learned meanwhile.
     * Returns the rows changed (0 when it already had that value).
     */
    suspend fun setExcludedFromAnalytics(transactionId: Long, excluded: Boolean): Int {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            val tx = demoDataStore.getTransactionById(transactionId) ?: return 0
            if (demoDataStore.isTransactionFrozen(tx)) return 0
            demoDataStore.updateTransaction(tx.copy(excludedFromAnalytics = excluded, updatedAt = LocalDateTime.now()))
            return 1
        }
        val existing = transactionDao.getTransactionById(transactionId) ?: return 0
        if (isTransactionFrozen(existing, bypassDemo = true)) return 0
        return transactionDao.setExcludedFromAnalytics(transactionId, excluded, LocalDateTime.now())
    }

    /** See [TransactionDao.getMovableMerchantRowIds]. */
    suspend fun getMovableMerchantRowIds(merchantName: String, category: String, types: Collection<TransactionType>): List<Long> =
        transactionDao.getMovableMerchantRowIds(merchantName, category, types.map { it.name })

    /** Moves the rows of [ids] still in [from] to [to], in chunks under SQLite's variable limit; returns the count. */
    suspend fun moveCategory(ids: List<Long>, from: String, to: String): Int =
        ids.chunked(500).sumOf { transactionDao.moveCategory(it, from, to) }
    
    suspend fun getOtherTransactionCountForMerchant(merchantName: String, excludeId: Long): Int {
        return transactionDao.getTransactionCountForMerchant(merchantName, excludeId)
    }

    suspend fun countExplicitProfileMismatchForAccount(
        bankName: String,
        accountLast4: String,
        profileId: Long
    ): Int {
        return transactionDao.countExplicitProfileMismatchForAccount(bankName, accountLast4, profileId)
    }

    suspend fun setProfileForAccountTransactions(
        bankName: String,
        accountLast4: String,
        profileId: Long
    ): Int {
        return transactionDao.setProfileForAccountTransactions(
            bankName,
            accountLast4,
            profileId,
            LocalDateTime.now()
        )
    }
    
    // Additional methods for Home screen
    data class MonthlyBreakdown(
        val total: BigDecimal,
        val income: BigDecimal,
        val expenses: BigDecimal
    )
    
    fun getCurrentMonthBreakdown(): Flow<MonthlyBreakdown> {
        return getTransactionsForCurrentMonth()
            .map { transactions ->
                transactions.toMonthlyBreakdown()
            }
    }
    
    fun getCurrentMonthTotal(): Flow<BigDecimal> {
        return getCurrentMonthBreakdown().map { it.total }
    }
    
    fun getLastMonthBreakdown(): Flow<MonthlyBreakdown> {
        return getTransactionsForComparableLastMonth()
            .map { transactions ->
                transactions.toMonthlyBreakdown()
            }
    }
    
    fun getLastMonthTotal(): Flow<BigDecimal> {
        return getLastMonthBreakdown().map { it.total }
    }

    // Currency-grouped breakdown methods
    fun getCurrentMonthBreakdownByCurrency(): Flow<Map<String, MonthlyBreakdown>> {
        return getTransactionsForCurrentMonth()
            .map { transactions ->
                transactions.toMonthlyBreakdownByCurrency()
            }
    }

    fun getLastMonthBreakdownByCurrency(): Flow<Map<String, MonthlyBreakdown>> {
        return getTransactionsForComparableLastMonth()
            .map { transactions ->
                transactions.toMonthlyBreakdownByCurrency()
            }
    }

    private fun getTransactionsForCurrentMonth(): Flow<List<TransactionEntity>> {
        val now = LocalDate.now()
        return userPreferencesRepository.budgetCycleStartDay.flatMapLatest { startDay ->
            val (cycleStart, cycleEnd) = BudgetCycle.currentCycle(now, startDay)
            val startDate = cycleStart.atStartOfDay()
            val endDate = cycleEnd.atTime(LocalTime.MAX)
            getTransactionsBetweenDates(startDate, endDate)
                // Monthly spending summary ignores analytics-excluded and loan-linked transactions (#451, #800).
                .map { txns -> txns.forTotals() }
        }
    }

    private fun getTransactionsForComparableLastMonth(): Flow<List<TransactionEntity>> {
        val now = LocalDate.now()
        return userPreferencesRepository.budgetCycleStartDay.flatMapLatest { startDay ->
            val current = BudgetCycle.currentCycle(now, startDay)
            val (prevStart, prevEnd) = BudgetCycle.previousCycle(current, startDay)
            val startDate = prevStart.atStartOfDay()
            val endDate = prevEnd.atTime(LocalTime.MAX)
            getTransactionsBetweenDates(startDate, endDate)
                // Monthly spending summary ignores analytics-excluded and loan-linked transactions (#451, #800).
                .map { txns -> txns.forTotals() }
        }
    }

    private fun List<TransactionEntity>.toMonthlyBreakdown(): MonthlyBreakdown {
        val income = sumTransactionType(TransactionType.INCOME)
        val expenses = sumTransactionType(TransactionType.EXPENSE)
        return MonthlyBreakdown(
            total = income - expenses,
            income = income,
            expenses = expenses
        )
    }

    private fun List<TransactionEntity>.toMonthlyBreakdownByCurrency(): Map<String, MonthlyBreakdown> {
        return forTotals()
            .groupBy { it.currency }
            .mapValues { (_, transactions) -> transactions.toMonthlyBreakdown() }
    }

    private fun List<TransactionEntity>.sumTransactionType(type: TransactionType): BigDecimal {
        return forTotals().filter { it.transactionType == type }
            .fold(BigDecimal.ZERO) { acc, transaction -> acc + transaction.amount }
    }
    
    fun getRecentTransactions(limit: Int = 5): Flow<List<TransactionEntity>> = withDemoBranch(
        demoFlow = { demoDataStore!!.transactions.map { it.filter { t -> !t.isDeleted && t.duplicateOfId == null }.take(limit) } },
        realFlow = { transactionDao.getRecentTransactions(limit) }
    )

    fun getTransactionsByAccount(bankName: String, accountLast4: String): Flow<List<TransactionEntity>> = withDemoBranch(
        demoFlow = {
            demoDataStore!!.transactions.map { list ->
                list.filter { !it.isDeleted && it.duplicateOfId == null &&
                    (it.bankName?.equals(bankName, ignoreCase = true) == true || (bankName.isEmpty() && it.bankName == null)) &&
                    (it.accountNumber?.equals(accountLast4, ignoreCase = true) == true || (accountLast4.isEmpty() && it.accountNumber == null))
                }
            }
        },
        realFlow = { transactionDao.getTransactionsByAccount(bankName, accountLast4) }
    )

    suspend fun countByAccount(bankName: String, accountLast4: String): Int {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.transactions.value.count { !it.isDeleted && it.duplicateOfId == null &&
                (it.bankName?.equals(bankName, ignoreCase = true) == true || (bankName.isEmpty() && it.bankName == null)) &&
                (it.accountNumber?.equals(accountLast4, ignoreCase = true) == true || (accountLast4.isEmpty() && it.accountNumber == null))
            }
        }
        return transactionDao.countByAccount(bankName, accountLast4)
    }

    fun observeAllSplits(): Flow<List<TransactionSplitEntity>> = withDemoBranch(
        demoFlow = { demoDataStore!!.splits.map { it.values.flatten() } },
        realFlow = { transactionSplitDao.observeSplitsForActiveTransactions() }
    )

    /**
     * Bulk re-target every transaction on the source account to the target
     * account. Used by the account-merge feature (#368). Returns the row
     * count actually updated. Caller cleans up the source account's balance
     * rows afterwards via [AccountBalanceRepository.deleteAccount].
     */
    suspend fun mergeAccountTransactions(
        sourceBankName: String,
        sourceAccountLast4: String,
        targetBankName: String,
        targetAccountLast4: String
    ): Int = transactionDao.mergeAccountTransactions(
        sourceBankName = sourceBankName,
        sourceAccountLast4 = sourceAccountLast4,
        targetBankName = targetBankName,
        targetAccountLast4 = targetAccountLast4,
        updatedAt = LocalDateTime.now()
    )

    /** Re-target TRANSFER from/to-account refs after an account merge (#368). */
    suspend fun retargetTransferLegRefs(
        sourceBankName: String,
        sourceAccountLast4: String,
        targetAccountLast4: String,
        targetBankName: String = sourceBankName
    ): Int {
        val ids = transactionDao.getAccountTransferLegRefIds(sourceBankName, sourceAccountLast4)
        return ids.chunked(500).sumOf { batch ->
            transactionDao.retargetTransferLegRefs(
                transactionIds = batch,
                sourceBankName = sourceBankName,
                targetBankName = targetBankName,
                sourceAccountLast4 = sourceAccountLast4,
                targetAccountLast4 = targetAccountLast4,
                updatedAt = LocalDateTime.now()
            )
        }
    }

    fun getTransactionsByAccountAndDateRange(
        bankName: String,
        accountLast4: String,
        startDate: LocalDateTime,
        endDate: LocalDateTime
    ): Flow<List<TransactionEntity>> {
        return transactionDao.getTransactionsByAccountAndDateRange(bankName, accountLast4, startDate, endDate)
    }

    // Methods for batch rule application
    suspend fun getAllTransactionsList(bypassDemo: Boolean = false): List<TransactionEntity> {
        if (!bypassDemo && demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.transactions.value.filter { !it.isDeleted && it.duplicateOfId == null }
        }
        return transactionDao.getAllTransactionsChunked()
    }

    suspend fun getUncategorizedTransactions(): List<TransactionEntity> {
        // Get all transactions without a category or with "Others" category
        return getAllTransactionsList().filter { transaction ->
            transaction.category.isNullOrBlank() || transaction.category == "Others"
        }
    }

    // ========== Transaction Split Methods ==========

    /**
     * Gets a transaction with its splits.
     */
    fun getTransactionWithSplits(transactionId: Long): Flow<TransactionWithSplits?> = withDemoBranch(
        demoFlow = { demoDataStore!!.getTransactionWithSplits(transactionId) },
        realFlow = { transactionSplitDao.getTransactionWithSplits(transactionId) }
    )

    /**
     * Gets transactions with their splits for a date range and currency.
     * Useful for analytics that need to consider split amounts by category.
     */
    fun getTransactionsWithSplitsFiltered(
        startDate: LocalDate,
        endDate: LocalDate,
        currency: String
    ): Flow<List<TransactionWithSplits>> = withDemoBranch(
        demoFlow = { demoDataStore!!.observeTransactionsWithSplits() },
        realFlow = {
            transactionSplitDao.getTransactionsWithSplitsFiltered(
                startDate.atStartOfDay(),
                endDate.atTime(23, 59, 59),
                currency
            )
        }
    )

    /**
     * Gets transactions with their splits for a date range across all currencies.
     * Used for unified currency mode where all currencies are loaded and converted.
     */
    fun getTransactionsWithSplitsFiltered(
        startDate: LocalDate,
        endDate: LocalDate
    ): Flow<List<TransactionWithSplits>> = withDemoBranch(
        demoFlow = { demoDataStore!!.observeTransactionsWithSplits() },
        realFlow = {
            transactionSplitDao.getTransactionsWithSplitsAllCurrencies(
                startDate.atStartOfDay(),
                endDate.atTime(23, 59, 59)
            )
        }
    )

    /**
     * Gets a transaction with its splits synchronously.
     */
    suspend fun getTransactionWithSplitsSync(transactionId: Long): TransactionWithSplits? {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            val tx = demoDataStore.getTransactionById(transactionId) ?: return null
            return TransactionWithSplits(tx, demoDataStore.splits.value[tx.id] ?: emptyList())
        }
        return transactionSplitDao.getTransactionWithSplitsSync(transactionId)
    }

    /**
     * Gets splits for a specific transaction.
     */
    fun getSplitsForTransaction(transactionId: Long): Flow<List<TransactionSplitEntity>> = withDemoBranch(
        demoFlow = { demoDataStore!!.getSplitsForTransaction(transactionId) },
        realFlow = { transactionSplitDao.getSplitsForTransaction(transactionId) }
    )

    /**
     * Checks if a transaction has splits.
     */
    suspend fun hasSplits(transactionId: Long): Boolean {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return !demoDataStore.splits.value[transactionId].isNullOrEmpty()
        }
        return transactionSplitDao.hasSplits(transactionId)
    }

    /**
     * Saves splits for a transaction, replacing any existing splits.
     */
    suspend fun saveSplits(transactionId: Long, splits: List<TransactionSplitEntity>) {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            demoDataStore.saveSplits(transactionId, splits)
            return
        }
        // Delete existing splits
        transactionSplitDao.deleteSplitsForTransaction(transactionId)
        // Insert new splits
        if (splits.isNotEmpty()) {
            transactionSplitDao.insertSplits(splits.map { it.copy(transactionId = transactionId) })
        }
    }

    /**
     * Removes all splits from a transaction.
     */
    suspend fun removeSplits(transactionId: Long) {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            demoDataStore.removeSplits(transactionId)
            return
        }
        transactionSplitDao.deleteSplitsForTransaction(transactionId)
    }

    /**
     * Inserts a single split.
     */
    suspend fun insertSplit(split: TransactionSplitEntity): Long =
        transactionSplitDao.insertSplit(split)

    /**
     * Updates a split.
     */
    suspend fun updateSplit(split: TransactionSplitEntity) =
        transactionSplitDao.updateSplit(split)

    /**
     * Deletes a single split.
     */
    suspend fun deleteSplit(split: TransactionSplitEntity) =
        transactionSplitDao.deleteSplit(split)

    fun observeUnreviewedTagTransactions(): Flow<List<TransactionEntity>> = withDemoBranch(
        demoFlow = {
            demoDataStore!!.transactions.map { list ->
                list.filter {
                    !it.isDeleted &&
                        it.duplicateOfId == null &&
                        (it.transactionType == TransactionType.EXPENSE || it.transactionType == TransactionType.CREDIT) &&
                        !it.isTagReviewed
                }.sortedByDescending { it.dateTime }
            }
        },
        realFlow = { transactionDao.observeUnreviewedTagTransactions() }
    )

    fun observeUnreviewedTagCount(): Flow<Int> = withDemoBranch(
        demoFlow = {
            demoDataStore!!.transactions.map { list ->
                list.count {
                    !it.isDeleted &&
                        it.duplicateOfId == null &&
                        (it.transactionType == TransactionType.EXPENSE || it.transactionType == TransactionType.CREDIT) &&
                        !it.isTagReviewed
                }
            }
        },
        realFlow = { transactionDao.observeUnreviewedTagCount() }
    )

    suspend fun getUnreviewedTagTransactionsBetween(
        start: LocalDateTime,
        endExclusive: LocalDateTime
    ): List<TransactionEntity> {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.transactions.value.filter {
                !it.isDeleted &&
                    it.duplicateOfId == null &&
                    (it.transactionType == TransactionType.EXPENSE || it.transactionType == TransactionType.CREDIT) &&
                    !it.isTagReviewed &&
                    !it.dateTime.isBefore(start) &&
                    it.dateTime.isBefore(endExclusive)
            }.sortedByDescending { it.dateTime }
        }
        return transactionDao.getUnreviewedTagTransactionsBetween(start, endExclusive)
    }

    suspend fun markTagsReviewed(ids: List<Long>, bypassDemo: Boolean = false) {
        if (ids.isEmpty()) return
        if (!bypassDemo && demoModeManager?.isDemoActive == true && demoDataStore != null) {
            demoDataStore.markTagsReviewed(ids)
            return
        }
        ids.chunked(500).forEach { chunk ->
            transactionDao.markTagsReviewedByIds(chunk)
        }
    }

    suspend fun markTagsReviewedBetween(
        start: LocalDateTime,
        endExclusive: LocalDateTime,
        bypassDemo: Boolean = false
    ) {
        if (!bypassDemo && demoModeManager?.isDemoActive == true && demoDataStore != null) {
            demoDataStore.markTagsReviewedBetween(start, endExclusive)
            return
        }
        transactionDao.markTagsReviewedBetween(start, endExclusive)
    }
}