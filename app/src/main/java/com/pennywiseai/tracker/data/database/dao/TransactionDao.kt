package com.pennywiseai.tracker.data.database.dao

import androidx.room3.*
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import kotlinx.coroutines.flow.Flow
import java.math.BigDecimal
import java.time.LocalDateTime

data class WinnerDuplicateCount(
    @ColumnInfo(name = "winner_id") val winnerId: Long,
    @ColumnInfo(name = "duplicate_count") val duplicateCount: Int
)

data class TransactionIdHashTuple(
    @ColumnInfo(name = "id") val id: Long,
    @ColumnInfo(name = "transaction_hash") val transactionHash: String
)

/**
 * Every list read here is @Transaction (#1500). The system SQLite reads a result in
 * CursorWindows of about 3,500 transaction rows and re-runs the query for each later
 * window; outside a transaction a write in between shifts the rows, or crashes the read
 * with "Couldn't read row N from CursorWindow" when the result has shrunk. A transaction
 * keeps every window on one snapshot.
 */
@Dao
interface TransactionDao {

    // ── Split-bill shares (#346): transactions.lent_shares_total mirrors loan_shares ──

    @Transaction
    @Query("SELECT amount FROM loan_shares WHERE transaction_id = :transactionId")
    suspend fun getShareAmounts(transactionId: Long): List<BigDecimal>

    @Query("UPDATE transactions SET lent_shares_total = :total, updated_at = strftime('%Y-%m-%dT%H:%M:%f', 'now', 'localtime') WHERE id = :transactionId")
    suspend fun setLentSharesTotal(transactionId: Long, total: BigDecimal?)

    @Query("UPDATE loan_shares SET transaction_id = :toId WHERE transaction_id = :fromId")
    suspend fun repointShares(fromId: Long, toId: Long)

    /**
     * Re-derives `lent_shares_total` from the transaction's `loan_shares` rows,
     * the one source of truth; a no-op (no `updated_at` bump) when it already agrees.
     */
    @androidx.room3.Transaction
    suspend fun syncLentSharesTotal(transactionId: Long) {
        val current = getTransactionById(transactionId) ?: return
        val amounts = getShareAmounts(transactionId)
        val total = if (amounts.isEmpty()) null else amounts.fold(BigDecimal.ZERO, BigDecimal::add)
        val same = if (total == null || current.lentSharesTotal == null) total == current.lentSharesTotal
        else total.compareTo(current.lentSharesTotal) == 0
        if (!same) setLentSharesTotal(transactionId, total)
    }

    /**
     * Moves a duplicate's split shares to the row that survives it, when that
     * row can take them: an expense in the same currency, not marked as a loan,
     * not split itself, and at least as large. Returns whether they moved.
     */
    @androidx.room3.Transaction
    suspend fun moveSharesToKeeper(fromId: Long, toId: Long): Boolean {
        if (fromId == toId) return false
        val moving = getShareAmounts(fromId)
        if (moving.isEmpty()) return false
        val from = getTransactionById(fromId) ?: return false
        val keeper = getTransactionById(toId) ?: return false
        val fits = keeper.transactionType == TransactionType.EXPENSE && keeper.loanId == null &&
            getShareAmounts(toId).isEmpty() && keeper.currency.equals(from.currency, ignoreCase = true) &&
            moving.fold(BigDecimal.ZERO, BigDecimal::add) <= keeper.amount
        if (!fits) return false
        repointShares(fromId, toId)
        syncLentSharesTotal(fromId)
        syncLentSharesTotal(toId)
        return true
    }
    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE duplicate_of_id IS NULL AND (
            (currency = :currency AND updated_at >= :start AND updated_at <= :end)
            OR (currency != :currency AND id IN (
                SELECT transaction_id FROM webhook_delivered_transactions WHERE profile_id = :profileId
            ))
        )
        ORDER BY updated_at, id
    """)
    suspend fun getWebhookChanges(start: LocalDateTime, end: LocalDateTime, currency: String, profileId: String = ""): List<TransactionEntity>

    @Transaction
    @Query("""
        SELECT * FROM transactions WHERE duplicate_of_id IS NULL AND currency != :currency AND id IN (
            SELECT transaction_id FROM webhook_delivered_transactions WHERE profile_id = :profileId
        ) ORDER BY updated_at, id
    """)
    suspend fun getWebhookCurrencyRemovals(currency: String, profileId: String): List<TransactionEntity>

    @Query("SELECT COUNT(*) || ':' || COALESCE(MAX(updated_at), '') FROM transactions")
    fun observeTransactionMutationSignal(): Flow<String?>

    @Query("SELECT COUNT(*) FROM transactions WHERE is_deleted = 0 AND duplicate_of_id IS NULL")
    suspend fun getTransactionCount(): Int

    @Query("""
        SELECT category FROM transactions
        WHERE is_deleted = 0
          AND duplicate_of_id IS NULL
          AND LOWER(merchant_name) = LOWER(:merchantName)
          AND category != ''
        ORDER BY date_time DESC
        LIMIT 1
    """)
    suspend fun getLatestCategoryForMerchant(merchantName: String): String?

    @Query("SELECT * FROM transactions WHERE is_deleted = 0 AND duplicate_of_id IS NULL ORDER BY date_time DESC, id DESC LIMIT :limit")
    fun getRecentTransactions(limit: Int): Flow<List<TransactionEntity>>

    @Query("SELECT DISTINCT receipt_path FROM transactions WHERE is_deleted = 0 AND receipt_path IS NOT NULL")
    suspend fun getAllActiveReceiptPathsSync(): List<String>

    @Query("SELECT id, transaction_hash FROM transactions WHERE is_deleted = 0")
    suspend fun getActiveIdHashPairsSync(): List<TransactionIdHashTuple>

    @Query("SELECT id FROM transactions WHERE is_deleted = 0 AND duplicate_of_id IS NULL ORDER BY date_time DESC, id DESC")
    suspend fun getActiveWinnerIdsOrdered(): List<Long>

    @Query("SELECT id FROM transactions WHERE is_deleted = 0 ORDER BY date_time DESC, id DESC")
    suspend fun getAllActiveIdsIncludingDuplicatesOrdered(): List<Long>

    @Query("""
        SELECT id FROM transactions
        WHERE is_deleted = 0
          AND duplicate_of_id IS NULL
          AND date_time BETWEEN :startDate AND :endDate
        ORDER BY date_time DESC, id DESC
    """)
    suspend fun getActiveWinnerIdsBetweenDates(
        startDate: LocalDateTime,
        endDate: LocalDateTime
    ): List<Long>

    @Query("SELECT * FROM transactions WHERE id IN (:ids) ORDER BY date_time DESC, id DESC")
    suspend fun getTransactionsByIdsRaw(ids: List<Long>): List<TransactionEntity>

    suspend fun loadTransactionsByIdsSafely(ids: List<Long>, initialChunkSize: Int = 100): List<TransactionEntity> {
        if (ids.isEmpty()) return emptyList()
        val result = ArrayList<TransactionEntity>(ids.size)
        val pending = ArrayDeque<List<Long>>()
        ids.chunked(initialChunkSize).forEach { pending.addLast(it) }
        while (pending.isNotEmpty()) {
            val chunk = pending.removeFirst()
            try {
                result.addAll(getTransactionsByIdsRaw(chunk))
            } catch (e: IllegalStateException) {
                if (chunk.size <= 1) throw e
                val mid = chunk.size / 2
                pending.addFirst(chunk.subList(mid, chunk.size))
                pending.addFirst(chunk.subList(0, mid))
            }
        }
        return result
    }

    @androidx.room3.Transaction
    suspend fun getAllTransactionsChunked(): List<TransactionEntity> =
        loadTransactionsByIdsSafely(getActiveWinnerIdsOrdered())

    @androidx.room3.Transaction
    suspend fun getAllTransactions(): List<TransactionEntity> =
        getAllTransactionsChunked()

    @androidx.room3.Transaction
    suspend fun getAllActiveTransactionsIncludingDuplicatesSync(): List<TransactionEntity> =
        loadTransactionsByIdsSafely(getAllActiveIdsIncludingDuplicatesOrdered())

    @androidx.room3.Transaction
    suspend fun getTransactionsBetweenDatesChunked(
        startDate: LocalDateTime,
        endDate: LocalDateTime
    ): List<TransactionEntity> =
        loadTransactionsByIdsSafely(getActiveWinnerIdsBetweenDates(startDate, endDate))

    @Query("SELECT * FROM transactions WHERE is_deleted = 0 AND duplicate_of_id IN (:winnerIds) ORDER BY date_time ASC, id ASC")
    suspend fun getDuplicatesForWinnerIds(winnerIds: List<Long>): List<TransactionEntity>

    @Query("SELECT * FROM transactions WHERE id = :transactionId")
    suspend fun getTransactionById(transactionId: Long): TransactionEntity?
    
    @Query("""
        SELECT * FROM transactions
        WHERE is_deleted = 0
        AND duplicate_of_id IS NULL
        AND date_time BETWEEN :startDate AND :endDate
        ORDER BY date_time DESC
    """)
    fun getTransactionsBetweenDates(
        startDate: LocalDateTime,
        endDate: LocalDateTime
    ): Flow<List<TransactionEntity>>

    /**
     * Optimized query that filters transactions at the database level.
     * Combines date range, currency, and transaction type filters to reduce memory usage.
     *
     * @param startDate Start of the date range (inclusive)
     * @param endDate End of the date range (inclusive)
     * @param currency Currency code to filter by (e.g., "INR", "USD")
     * @param transactionType Optional transaction type filter (null means all types)
     * @return Flow of filtered transactions ordered by date descending
     */
    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE is_deleted = 0
        AND duplicate_of_id IS NULL
        AND date_time BETWEEN :startDate AND :endDate
        AND currency = :currency
        AND (:transactionType IS NULL OR transaction_type = :transactionType)
        ORDER BY date_time DESC
    """)
    fun getTransactionsFiltered(
        startDate: LocalDateTime,
        endDate: LocalDateTime,
        currency: String,
        transactionType: TransactionType?
    ): Flow<List<TransactionEntity>>

    @Transaction
    @Query("""
        SELECT * FROM transactions 
        WHERE is_deleted = 0 
        AND duplicate_of_id IS NULL
        AND transaction_type = :type 
        ORDER BY date_time DESC
    """)
    fun getTransactionsByType(type: TransactionType): Flow<List<TransactionEntity>>

    @Transaction
    @Query("""
        SELECT * FROM transactions 
        WHERE is_deleted = 0 
        AND duplicate_of_id IS NULL
        AND category = :category 
        ORDER BY date_time DESC
    """)
    fun getTransactionsByCategory(category: String): Flow<List<TransactionEntity>>

    @Transaction
    @Query("""
        SELECT * FROM transactions 
        WHERE is_deleted = 0 
        AND duplicate_of_id IS NULL
        AND (merchant_name LIKE '%' || :searchQuery || '%' 
        OR description LIKE '%' || :searchQuery || '%'
        OR reference LIKE '%' || :searchQuery || '%'
        OR sms_body LIKE '%' || :searchQuery || '%') 
        ORDER BY date_time DESC
    """)
    fun searchTransactions(searchQuery: String): Flow<List<TransactionEntity>>
    @Transaction
    
    @Query("SELECT DISTINCT category FROM transactions WHERE is_deleted = 0 AND duplicate_of_id IS NULL ORDER BY category ASC")
    fun getAllCategories(): Flow<List<String>>

    @Transaction
    @Query("""
        SELECT category FROM transactions
        WHERE is_deleted = 0 AND duplicate_of_id IS NULL
        GROUP BY category
        ORDER BY COUNT(*) DESC
    """)
    suspend fun getCategoriesByUsage(): List<String>

    @Transaction

    @Query("SELECT DISTINCT merchant_name FROM transactions WHERE is_deleted = 0 AND duplicate_of_id IS NULL ORDER BY merchant_name ASC")
    fun getAllMerchants(): Flow<List<String>>
    
    @Query("""
        SELECT SUM(amount) FROM transactions 
        WHERE is_deleted = 0 
        AND duplicate_of_id IS NULL
        AND transaction_type = :type 
        AND date_time BETWEEN :startDate AND :endDate
    """)
    suspend fun getTotalAmountByTypeAndPeriod(
        type: TransactionType,
        startDate: LocalDateTime,
        endDate: LocalDateTime
    ): Double?
    
    @Query("""
        SELECT * FROM transaction_groups
        WHERE trip_start IS NOT NULL AND trip_start <= :now AND (trip_end IS NULL OR trip_end >= :now)
        ORDER BY trip_start DESC LIMIT 1
    """)
    suspend fun getRunningTrip(now: LocalDateTime): TransactionGroupEntity?

    @Query("UPDATE transactions SET group_id = NULL WHERE id = :id AND group_id IS NOT NULL AND group_id NOT IN (SELECT id FROM transaction_groups)")
    suspend fun clearDanglingGroup(id: Long)

    @Query("UPDATE transactions SET group_id = NULL WHERE transaction_hash IN (:hashes) AND group_id IS NOT NULL AND group_id NOT IN (SELECT id FROM transaction_groups)")
    suspend fun clearDanglingGroups(hashes: List<String>)

    @Transaction
    suspend fun insertClearingDanglingGroup(transaction: TransactionEntity): Long {
        val id = insertTransaction(transaction)
        if (id != -1L && transaction.groupId != null) clearDanglingGroup(id)
        return id
    }

    @Transaction
    suspend fun insertAllClearingDanglingGroups(transactions: List<TransactionEntity>) {
        insertTransactions(transactions)
        transactions.filter { it.groupId != null }.map { it.transactionHash }.chunked(500).forEach { clearDanglingGroups(it) }
    }

    @Query("SELECT transaction_hash FROM trip_exclusions WHERE group_id = :groupId")
    suspend fun getTripExclusions(groupId: Long): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTransaction(transaction: TransactionEntity): Long
    
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTransactions(transactions: List<TransactionEntity>)
    
    @Update
    suspend fun updateTransaction(transaction: TransactionEntity)

    @Query("UPDATE transactions SET balance_after = NULL WHERE id = :id")
    suspend fun clearBalanceAfter(id: Long)

    @Query("SELECT * FROM transactions WHERE transfer_pair_id = :pairId AND id != :id AND is_deleted = 0 AND duplicate_of_id IS NULL LIMIT 1")
    suspend fun getLivePairPartner(pairId: String, id: Long): TransactionEntity?

    @Delete
    suspend fun deleteTransaction(transaction: TransactionEntity)
    
    @Query("DELETE FROM transactions WHERE id = :transactionId")
    suspend fun deleteTransactionById(transactionId: Long)
    
    /** @return the number of rows actually removed. */
    @Query("DELETE FROM transactions")
    suspend fun deleteAllTransactions(): Int

    /**
     * Every row in the table, soft-deleted ones included, observed so the
     * "delete all" confirmation keeps showing what it is actually about to
     * remove — a background SMS scan writing a row while the dialog is open
     * moves the number the user is consenting to, rather than leaving them
     * looking at a stale one.
     */
    @Query("SELECT COUNT(*) FROM transactions")
    fun observeAllTransactionCount(): Flow<Int>

    /** Live count of transactions the user can see (soft-deleted and duplicate rows excluded). */
    @Query("SELECT COUNT(*) FROM transactions WHERE is_deleted = 0 AND duplicate_of_id IS NULL")
    fun observeActiveTransactionCount(): Flow<Int>

    /**
     * One-shot row count, read *inside* the delete-all transaction to check that
     * the table still holds exactly what the user confirmed before anything is
     * removed.
     */
    @Query("SELECT COUNT(*) FROM transactions")
    suspend fun countAllTransactions(): Int

    /**
     * Refreshes `counts_as_spending` (#1830) for all live transfers into a LOAN account.
     * Excludes loan-to-loan transfers and linked duplicates; preserves flags on transfers
     * whose destination loan account was deleted so past months' spending never changes.
     */
    @Query(
        """
        UPDATE transactions SET counts_as_spending = (transaction_type = 'TRANSFER'
          AND duplicate_of_id IS NULL
          AND IFNULL((
            SELECT UPPER(ab.account_type) FROM account_balances ab
            WHERE ab.bank_name = IFNULL(transactions.from_bank_name,
                CASE WHEN transactions.account_number = transactions.from_account THEN transactions.bank_name END)
              AND ab.account_last4 = transactions.from_account
              AND ab.account_type IS NOT NULL
            ORDER BY ab.timestamp DESC, ab.id DESC LIMIT 1), '') != 'LOAN'
          AND (
            IFNULL((
                SELECT UPPER(ab.account_type) FROM account_balances ab
                WHERE ab.bank_name = transactions.to_bank_name AND ab.account_last4 = transactions.to_account
                  AND ab.account_type IS NOT NULL
                ORDER BY ab.timestamp DESC, ab.id DESC LIMIT 1), '') = 'LOAN'
            OR (counts_as_spending = 1 AND to_bank_name IS NOT NULL AND to_account IS NOT NULL AND NOT EXISTS (
                SELECT 1 FROM account_balances ab
                WHERE ab.bank_name = transactions.to_bank_name AND ab.account_last4 = transactions.to_account))))
        """
    )
    suspend fun refreshAllCountsAsSpending(): Int


    /**
     * The "rebuild from scratch" resync: deletes only rows the SMS inbox can
     * rebuild — active, parsed from an SMS, and not loan-linked, grouped
     * (#401), split with people (#346) or put toward a goal (#914: the hard delete would cascade the
     * contribution away). Everything else is kept, since nothing would bring it back:
     * manual / chat / CSV / recurring rows (no sender), PDF imports ("… PDF"
     * sender), bank-app notification rows ([notificationAliases]), and rows
     * the user deleted (kept so the rescan doesn't resurrect them, #703).
     * Only rows dated at/after [from] go: the rebuild re-reads the inbox from
     * there, so an older SMS row would never come back.
     *
     * Re-parse uses `transaction_hash` UNIQUE + `OnConflictStrategy.IGNORE`,
     * so the surviving rows are not duplicated when SMS is re-read.
     */
    @Query("""
        DELETE FROM transactions
        WHERE loan_id IS NULL AND group_id IS NULL AND is_deleted = 0
          AND is_frozen = 0
          AND NOT EXISTS (
              SELECT 1 FROM freeze_periods fp
              WHERE fp.is_enabled = 1
                AND datetime(date_time) BETWEEN datetime(fp.start_date_time) AND datetime(fp.end_date_time)
          )
          AND id NOT IN (SELECT transaction_id FROM goal_contributions WHERE transaction_id IS NOT NULL)
          AND id NOT IN (SELECT transaction_id FROM loan_shares)
          AND sms_sender IS NOT NULL
          AND sms_sender NOT LIKE '% PDF'
          AND sms_sender NOT IN (:notificationAliases)
          AND transaction_hash NOT LIKE 'taught_%'
          AND date_time >= :from
    """)
    suspend fun deleteRebuildableSmsTransactions(notificationAliases: List<String>, from: LocalDateTime)
    
    @Query("UPDATE transactions SET duplicate_of_id = NULL WHERE duplicate_of_id IS NOT NULL AND duplicate_of_id NOT IN (SELECT id FROM transactions)")
    suspend fun clearOrphanedDuplicateLinks()

    @androidx.room3.Transaction
    suspend fun deleteRebuildableSmsTransactionsAndRepair(notificationAliases: List<String>, from: LocalDateTime) {
        deleteRebuildableSmsTransactions(notificationAliases, from)
        clearOrphanedDuplicateLinks()
    }

    @Query("""
        UPDATE transactions SET category = :newCategory, updated_at = strftime('%Y-%m-%dT%H:%M:%f', 'now', 'localtime')
        WHERE merchant_name = :merchantName COLLATE NOCASE AND duplicate_of_id IS NULL
          AND is_frozen = 0
          AND NOT EXISTS (
              SELECT 1 FROM freeze_periods fp
              WHERE fp.is_enabled = 1
                AND datetime(date_time) BETWEEN datetime(fp.start_date_time) AND datetime(fp.end_date_time)
          )
    """)
    suspend fun updateCategoryForMerchant(merchantName: String, newCategory: String)

    @Query("""
        SELECT id FROM transactions
        WHERE merchant_name = :merchantName COLLATE NOCASE
          AND category != :newCategory
          AND is_deleted = 0
          AND duplicate_of_id IS NULL
          AND transaction_type IN ('EXPENSE', 'CREDIT')
          AND is_frozen = 0
          AND NOT EXISTS (
              SELECT 1 FROM freeze_periods fp
              WHERE fp.is_enabled = 1
                AND datetime(date_time) BETWEEN datetime(fp.start_date_time) AND datetime(fp.end_date_time)
          )
    """)
    suspend fun getIdsForMerchantCategoryTagSync(merchantName: String, newCategory: String): List<Long>

    @Query("SELECT * FROM transactions WHERE merchant_name = :merchantName COLLATE NOCASE AND is_deleted = 0 AND duplicate_of_id IS NULL")
    suspend fun getActiveTransactionsForMerchant(merchantName: String): List<TransactionEntity>

    /**
     * [merchantName]'s live rows of [types] still in [category], minus loan-linked,
     * split-bill and category-split rows: what learning a category may move.
     */
    @Transaction
    @Query("""
        SELECT id FROM transactions
        WHERE merchant_name = :merchantName COLLATE NOCASE
          AND category = :category
          AND is_deleted = 0
          AND duplicate_of_id IS NULL
          AND transaction_type IN (:types)
          AND loan_id IS NULL
          AND lent_shares_total IS NULL
          AND is_frozen = 0
          AND NOT EXISTS (
              SELECT 1 FROM freeze_periods fp
              WHERE fp.is_enabled = 1
                AND datetime(date_time) BETWEEN datetime(fp.start_date_time) AND datetime(fp.end_date_time)
          )
          AND id NOT IN (SELECT transaction_id FROM transaction_splits)
    """)
    suspend fun getMovableMerchantRowIds(merchantName: String, category: String, types: List<String>): List<Long>

    /** Moves the rows of [ids] that are still in [from] to [to]; returns the count. */
    @Query("""
        UPDATE transactions SET category = :to, updated_at = strftime('%Y-%m-%dT%H:%M:%f', 'now', 'localtime')
        WHERE id IN (:ids) AND category = :from
          AND is_frozen = 0
          AND NOT EXISTS (
              SELECT 1 FROM freeze_periods fp
              WHERE fp.is_enabled = 1
                AND datetime(date_time) BETWEEN datetime(fp.start_date_time) AND datetime(fp.end_date_time)
          )
    """)
    suspend fun moveCategory(ids: List<Long>, from: String, to: String): Int

    @Query("""
        UPDATE transactions SET category = :category, updated_at = :updatedAt
        WHERE id = :transactionId
          AND is_frozen = 0
          AND NOT EXISTS (
              SELECT 1 FROM freeze_periods fp
              WHERE fp.is_enabled = 1
                AND datetime(date_time) BETWEEN datetime(fp.start_date_time) AND datetime(fp.end_date_time)
          )
    """)
    suspend fun updateCategoryById(transactionId: Long, category: String, updatedAt: LocalDateTime)

    /** Flips only the "don't count" flag; 0 when it already had that value. */
    @Query("""
        UPDATE transactions SET excluded_from_analytics = :excluded, updated_at = :updatedAt
        WHERE id = :transactionId AND excluded_from_analytics != :excluded
          AND is_frozen = 0
          AND NOT EXISTS (
              SELECT 1 FROM freeze_periods fp
              WHERE fp.is_enabled = 1
                AND datetime(date_time) BETWEEN datetime(fp.start_date_time) AND datetime(fp.end_date_time)
          )
    """)
    suspend fun setExcludedFromAnalytics(transactionId: Long, excluded: Boolean, updatedAt: LocalDateTime): Int

    @Query("UPDATE transactions SET is_frozen = :frozen, updated_at = :updatedAt WHERE id = :transactionId")
    suspend fun setFrozen(transactionId: Long, frozen: Boolean, updatedAt: LocalDateTime)

    @Query("SELECT COUNT(*) FROM transactions WHERE merchant_name = :merchantName COLLATE NOCASE AND id != :excludeId AND is_deleted = 0 AND duplicate_of_id IS NULL")
    suspend fun getTransactionCountForMerchant(merchantName: String, excludeId: Long): Int

    @Transaction
    @Query("SELECT COUNT(*) FROM transactions WHERE bank_name = :bankName AND account_number = :accountLast4 AND is_deleted = 0 AND duplicate_of_id IS NULL AND profile_id IS NOT NULL AND profile_id != :profileId")
    suspend fun countExplicitProfileMismatchForAccount(bankName: String, accountLast4: String, profileId: Long): Int

    // Non-deleted transactions still attributed to a bank + account. Used to detect a
    // phantom account left behind after GPay dedup — one with balance rows but no
    // surviving transactions (#456).
    @Query("SELECT COUNT(*) FROM transactions WHERE bank_name = :bankName AND account_number = :accountLast4 AND is_deleted = 0 AND duplicate_of_id IS NULL")
    suspend fun countActiveTransactionsForAccount(bankName: String, accountLast4: String): Int

    @Query("""
        UPDATE transactions SET profile_id = :profileId, updated_at = :updatedAt
        WHERE bank_name = :bankName AND account_number = :accountLast4 AND is_deleted = 0 AND profile_id IS NOT NULL AND profile_id != :profileId
          AND is_frozen = 0
          AND NOT EXISTS (
              SELECT 1 FROM freeze_periods fp
              WHERE fp.is_enabled = 1
                AND datetime(date_time) BETWEEN datetime(fp.start_date_time) AND datetime(fp.end_date_time)
          )
    """)
    suspend fun setProfileForAccountTransactions(bankName: String, accountLast4: String, profileId: Long, updatedAt: LocalDateTime): Int

    @Transaction
    @Query("SELECT DISTINCT currency FROM transactions WHERE is_deleted = 0 AND duplicate_of_id IS NULL ORDER BY currency")
    fun getAllCurrencies(): Flow<List<String>>

    @Query("SELECT DISTINCT currency FROM transactions WHERE is_deleted = 0 AND duplicate_of_id IS NULL AND date_time BETWEEN :startDate AND :endDate ORDER BY currency")
    fun getCurrenciesForPeriod(startDate: LocalDateTime, endDate: LocalDateTime): Flow<List<String>>

    @Query("""
        SELECT * FROM transactions
        WHERE sms_body = :smsBody
          AND (sms_sender = :smsSender OR (:smsSender IS NULL AND sms_sender IS NULL))
          AND date_time BETWEEN :startDate AND :endDate
        ORDER BY is_deleted ASC, id ASC
    """)
    suspend fun getMatchingSmsInWindow(
        smsBody: String,
        smsSender: String?,
        startDate: LocalDateTime,
        endDate: LocalDateTime
    ): List<TransactionEntity>

    @Query("""
        SELECT duplicate_of_id AS winner_id, COUNT(*) AS duplicate_count
        FROM transactions
        WHERE is_deleted = 0 AND duplicate_of_id IS NOT NULL
        GROUP BY duplicate_of_id
    """)
    fun observeDuplicateCounts(): Flow<List<WinnerDuplicateCount>>

    @Query("""
        SELECT * FROM transactions
        WHERE duplicate_of_id = :winnerId AND is_deleted = 0
        ORDER BY date_time ASC, id ASC
    """)
    fun observeDuplicatesForTransaction(winnerId: Long): Flow<List<TransactionEntity>>

    @Query("""
        SELECT * FROM transactions
        WHERE duplicate_of_id = :winnerId AND is_deleted = 0
        ORDER BY date_time ASC, id ASC
    """)
    suspend fun getDuplicatesForTransaction(winnerId: Long): List<TransactionEntity>

    @Query("SELECT sms_sender FROM transactions WHERE duplicate_of_id = :winnerId AND is_deleted = 0 AND sms_sender IS NOT NULL")
    suspend fun getDuplicateSendersForWinner(winnerId: Long): List<String>

    @Query("""
        UPDATE transactions SET updated_at = strftime('%Y-%m-%dT%H:%M:%f', 'now', 'localtime'), is_deleted = 1, transaction_hash = 'DELETED_' || id || '_' || transaction_hash
        WHERE duplicate_of_id = :winnerId AND is_deleted = 0
          AND is_frozen = 0
          AND NOT EXISTS (
              SELECT 1 FROM freeze_periods fp
              WHERE fp.is_enabled = 1
                AND datetime(date_time) BETWEEN datetime(fp.start_date_time) AND datetime(fp.end_date_time)
          )
    """)
    suspend fun softDeleteDuplicatesForWinner(winnerId: Long)

    @Query("""
        UPDATE transactions SET duplicate_of_id = :newWinnerId, updated_at = strftime('%Y-%m-%dT%H:%M:%f', 'now', 'localtime')
        WHERE duplicate_of_id = :oldWinnerId AND id != :newWinnerId AND is_deleted = 0
          AND is_frozen = 0
          AND NOT EXISTS (
              SELECT 1 FROM freeze_periods fp
              WHERE fp.is_enabled = 1
                AND datetime(date_time) BETWEEN datetime(fp.start_date_time) AND datetime(fp.end_date_time)
          )
    """)
    suspend fun reassignDuplicatesOwner(oldWinnerId: Long, newWinnerId: Long)

    @Query("""
        UPDATE transactions SET duplicate_of_id = :duplicateOfId, updated_at = :updatedAt
        WHERE id = :transactionId
          AND is_frozen = 0
          AND NOT EXISTS (
              SELECT 1 FROM freeze_periods fp
              WHERE fp.is_enabled = 1
                AND datetime(date_time) BETWEEN datetime(fp.start_date_time) AND datetime(fp.end_date_time)
          )
    """)
    suspend fun updateDuplicateOfId(transactionId: Long, duplicateOfId: Long?, updatedAt: LocalDateTime)

    @androidx.room3.Transaction
    suspend fun promoteDuplicateToWinnerInDb(oldWinnerId: Long, newWinnerId: Long, now: LocalDateTime) {
        updateDuplicateOfId(newWinnerId, null, now)
        reassignDuplicatesOwner(oldWinnerId, newWinnerId)
        updateDuplicateOfId(oldWinnerId, newWinnerId, now)
    }

    @androidx.room3.Transaction
    suspend fun mergeAsDuplicateInDb(mainId: Long, chosenId: Long, now: LocalDateTime) {
        reassignDuplicatesOwner(oldWinnerId = chosenId, newWinnerId = mainId)
        updateDuplicateOfId(transactionId = chosenId, duplicateOfId = mainId, updatedAt = now)
    }

    // Soft delete methods - also clear hash so it doesn't block new inserts with same details
    @Query("""
        UPDATE transactions SET updated_at = strftime('%Y-%m-%dT%H:%M:%f', 'now', 'localtime'), is_deleted = 1, transaction_hash = 'DELETED_' || id || '_' || transaction_hash
        WHERE id = :transactionId
          AND is_frozen = 0
          AND NOT EXISTS (
              SELECT 1 FROM freeze_periods fp
              WHERE fp.is_enabled = 1
                AND datetime(date_time) BETWEEN datetime(fp.start_date_time) AND datetime(fp.end_date_time)
          )
    """)
    suspend fun softDeleteTransaction(transactionId: Long)

    @Query("""
        UPDATE transactions SET updated_at = strftime('%Y-%m-%dT%H:%M:%f', 'now', 'localtime'), is_deleted = 1, transaction_hash = 'DELETED_' || id || '_' || transaction_hash
        WHERE transaction_hash = :transactionHash
          AND is_frozen = 0
          AND NOT EXISTS (
              SELECT 1 FROM freeze_periods fp
              WHERE fp.is_enabled = 1
                AND datetime(date_time) BETWEEN datetime(fp.start_date_time) AND datetime(fp.end_date_time)
          )
    """)
    suspend fun softDeleteByHash(transactionHash: String)

    /** Deleted rows read from an SMS: the backup keeps them so a rescan after a restore can't bring them back (#1690). */
    @Query("SELECT * FROM transactions WHERE is_deleted = 1 AND sms_body IS NOT NULL AND sms_body != ''")
    suspend fun getDeletedSmsTransactions(): List<TransactionEntity>

    // Method to check if transaction exists by hash (including deleted)
    @Query("SELECT * FROM transactions WHERE transaction_hash = :transactionHash LIMIT 1")
    suspend fun getTransactionByHash(transactionHash: String): TransactionEntity?

    @Transaction
    @Query("SELECT * FROM transactions WHERE transaction_hash IN (:transactionHashes)")
    suspend fun getTransactionsByHashes(transactionHashes: List<String>): List<TransactionEntity>

    /**
     * A SOFT-DELETED transaction from the exact same SMS (raw sender + body).
     * Used to keep deletion durable across app updates: the transaction_hash
     * includes the parsed amount, so a parser change can shift it and let a
     * re-scan re-insert a previously-deleted row. The raw SMS never changes, so
     * matching on it lets the scanner skip resurrecting a deleted txn even when
     * its hash no longer matches. (#703)
     */
    @Query(
        """
        SELECT * FROM transactions
        WHERE is_deleted = 1 AND sms_body = :smsBody
          AND (sms_sender = :smsSender OR (:smsSender IS NULL AND sms_sender IS NULL))
        LIMIT 1
        """
    )
    suspend fun getDeletedBySms(smsBody: String, smsSender: String?): TransactionEntity?

    /**
     * Any stored row for this exact SMS — an active one first, else a
     * soft-deleted one. The raw SMS is the stable identity of a transaction: the
     * hash includes the parsed amount, so it shifts whenever a parser fix changes
     * that amount, and a rescan must still recognise the SMS. (#886)
     */
    @Query(
        """
        SELECT * FROM transactions
        WHERE sms_body = :smsBody
          AND (sms_sender = :smsSender OR (:smsSender IS NULL AND sms_sender IS NULL))
        ORDER BY is_deleted ASC, id ASC
        LIMIT 1
        """
    )
    suspend fun getAnyBySms(smsBody: String, smsSender: String?): TransactionEntity?

    /**
     * Same as [getAnyBySms], bounded to [from]..[to] (used when checking whether a
     * restored deleted SMS record already exists locally).
     */
    @Query(
        """
        SELECT * FROM transactions
        WHERE sms_body = :smsBody
          AND (sms_sender = :smsSender OR (:smsSender IS NULL AND sms_sender IS NULL))
          AND date_time BETWEEN :from AND :to
        ORDER BY is_deleted ASC, id ASC
        LIMIT 1
        """
    )
    suspend fun getAnyBySmsBetween(smsBody: String, smsSender: String?, from: LocalDateTime, to: LocalDateTime): TransactionEntity?

    /**
     * Active rows that share their exact SMS with another active row — duplicates
     * left by earlier rescans (#886). Grouped and resolved by the caller.
     */
    @Transaction
    @Query(
        """
        SELECT t.* FROM transactions t
        INNER JOIN (
            SELECT sms_body AS body, IFNULL(sms_sender, '') AS sender FROM transactions
            WHERE is_deleted = 0 AND sms_body IS NOT NULL AND sms_body != ''
              AND transaction_hash NOT LIKE 'taught_%'
            GROUP BY sms_body, IFNULL(sms_sender, '')
            HAVING COUNT(*) > 1
        ) d ON t.sms_body = d.body AND IFNULL(t.sms_sender, '') = d.sender
        WHERE t.is_deleted = 0 AND t.transaction_hash NOT LIKE 'taught_%'
        ORDER BY t.sms_body, t.id
        """
    )
    suspend fun getActiveSmsDuplicateRows(): List<TransactionEntity>

    /**
     * Rewrites only amount and currency, and only while the row is still safe to
     * repair — checked here, at write time, not from an earlier read (#886):
     *  - it still holds the amount being repaired (anything the user saved since
     *    — category, note — is untouched, and a changed amount isn't overwritten)
     *  - it has no category splits or split-bill shares (#346) (they were sized to the old amount)
     *  - it isn't linked to a loan, unless the currency stays the same (loan
     *    totals sum their linked rows as one currency)
     *  - it holds no goal contributions, unless the currency stays the same (their
     *    shares are in the transaction's currency, #914)
     * @return rows changed: 0 when any of these no longer holds.
     */
    @Query(
        """
        UPDATE transactions
        SET amount = :amount, currency = :currency, updated_at = :now
        WHERE id = :id AND amount = :expectedAmount AND currency = :expectedCurrency
          AND is_frozen = 0
          AND NOT EXISTS (
              SELECT 1 FROM freeze_periods fp
              WHERE fp.is_enabled = 1
                AND datetime(date_time) BETWEEN datetime(fp.start_date_time) AND datetime(fp.end_date_time)
          )
          AND NOT EXISTS (SELECT 1 FROM transaction_splits WHERE transaction_id = :id)
          AND NOT EXISTS (SELECT 1 FROM loan_shares WHERE transaction_id = :id)
          AND (loan_id IS NULL OR currency = :currency)
          AND (currency = :currency OR NOT EXISTS (SELECT 1 FROM goal_contributions WHERE transaction_id = :id))
        """
    )
    suspend fun repairParsedAmount(
        id: Long,
        amount: BigDecimal,
        currency: String,
        now: LocalDateTime,
        expectedAmount: BigDecimal,
        expectedCurrency: String
    ): Int

    /**
     * The subset of [hashes] that already exist (including soft-deleted rows).
     * One query for the whole batch — used by CSV import to dedup a whole file
     * without issuing a per-row lookup.
     */
    @Transaction
    @Query("SELECT transaction_hash, bank_name FROM transactions WHERE transaction_hash IN (:hashes)")
    suspend fun getExistingHashes(hashes: List<String>): List<StoredHash>

    /** The fields a CSV import matches entries on (#1804), for every row dated from [from] to [to]. */
    @Query("SELECT date_time, merchant_name, amount, transaction_type, currency, bank_name, account_number FROM transactions WHERE date_time >= :from AND date_time <= :to")
    suspend fun getImportMatchRows(from: LocalDateTime, to: LocalDateTime): List<ImportMatchRow>

    /**
     * Find recent EXPENSE transactions whose merchant AND amount match —
     * used to surface candidate auto-pay charges when the user opens the
     * mark-as-paid sheet for a subscription (#412). Both filters matter:
     * a one-off ₹789 Netflix purchase shouldn't show up as a candidate
     * for a ₹499 monthly sub.
     *
     * Skips phantom rows we created ourselves (`subpay-...`, `autopay-...`
     * transaction hashes) so the user only sees real bank-derived
     * payments to link against.
     *
     * Amount comparison: `CAST(amount AS REAL)` handles the BigDecimal
     * text representation drift ("499" vs "499.00"). Tiny epsilon
     * (±₹0.01) absorbs any float-conversion rounding without matching
     * meaningfully different amounts.
     */
    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE LOWER(merchant_name) = LOWER(:merchant)
          AND CAST(amount AS REAL) BETWEEN CAST(:amount AS REAL) - 0.01
                                       AND CAST(:amount AS REAL) + 0.01
          AND transaction_type = 'EXPENSE'
          AND is_deleted = 0
          AND duplicate_of_id IS NULL
          AND date_time >= :since
          AND (transaction_hash NOT LIKE 'subpay-%' AND transaction_hash NOT LIKE 'autopay-%')
        ORDER BY date_time DESC
        LIMIT :limit
    """)
    suspend fun findRecentExpensesByMerchantAndAmount(
        merchant: String,
        amount: java.math.BigDecimal,
        since: LocalDateTime,
        limit: Int = 5,
    ): List<TransactionEntity>

    @Transaction
    @Query("""
        SELECT * FROM transactions 
        WHERE is_deleted = 0 
        AND duplicate_of_id IS NULL
        AND date_time BETWEEN :startDate AND :endDate 
        ORDER BY date_time DESC
    """)
    suspend fun getTransactionsBetweenDatesList(
        startDate: LocalDateTime,
        endDate: LocalDateTime
    ): List<TransactionEntity>

    /** One page of live rows with ids in ([after], [upTo]]: keeps a batch walk to a page in memory, and to the rows there when it began. */
    @Transaction
    @Query("SELECT * FROM transactions WHERE is_deleted = 0 AND id > :after AND id <= :upTo ORDER BY id LIMIT :limit")
    suspend fun getTransactionsPageAfter(after: Long, upTo: Long, limit: Int): List<TransactionEntity>

    @Query("SELECT MAX(id) FROM transactions WHERE is_deleted = 0")
    suspend fun maxLiveTransactionId(): Long?

    @Query("SELECT COUNT(*) FROM transactions WHERE is_deleted = 0")
    suspend fun countLiveTransactions(): Int

    @Query("SELECT MIN(date_time) FROM transactions WHERE is_deleted = 0")
    suspend fun getOldestTransactionDateTime(): LocalDateTime?

    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE is_deleted = 0
        AND duplicate_of_id IS NULL
        AND bank_name = :bankName
        AND (account_number = :accountLast4 OR account_number IS NULL)
        ORDER BY date_time DESC
    """)
    fun getTransactionsByAccount(
        bankName: String,
        accountLast4: String
    ): Flow<List<TransactionEntity>>

    /**
     * One-shot, strict-match transactions for an account — only rows explicitly
     * assigned to (bankName, accountLast4), excluding the `account_number IS NULL`
     * "any account at this bank" rows. Used to recompute a manual/cash account's
     * balance as opening + Σ(transactions).
     */
    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE is_deleted = 0
        AND duplicate_of_id IS NULL
        AND bank_name = :bankName
        AND account_number = :accountLast4
    """)
    suspend fun getTransactionsForAccountStrict(
        bankName: String,
        accountLast4: String
    ): List<TransactionEntity>

    /**
     * TRANSFER transactions touching an account on either side. A standalone transfer
     * is stored once with `from_account` / `to_account` (last-4 only, matching how the
     * transfer balance shift resolves accounts), so a manual account's recompute must
     * pull them by those columns — it doesn't carry the account in `account_number`.
     * A marked pair is two rows with the same from/to; see `utils/TransferPairs.kt`.
     */
    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE is_deleted = 0
        AND duplicate_of_id IS NULL
        AND transaction_type = 'TRANSFER'
        AND (from_account = :accountLast4 OR to_account = :accountLast4)
    """)
    suspend fun getTransfersForAccount(accountLast4: String): List<TransactionEntity>

    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE duplicate_of_id IS NULL
        AND transaction_type = 'TRANSFER' AND transfer_pair_id IS NULL
        AND (from_account IS NOT NULL OR to_account IS NOT NULL)
    """)
    suspend fun getUnlinkedTransfers(): List<TransactionEntity>

    @Query("UPDATE transactions SET transfer_pair_id = :pairId WHERE id IN (:ids)")
    suspend fun linkTransferPair(pairId: String, ids: List<Long>)

    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE is_deleted = 0
        AND duplicate_of_id IS NULL
        AND bank_name = :bankName
        AND account_number = :accountLast4
        AND date_time BETWEEN :startDate AND :endDate
        ORDER BY date_time DESC
    """)
    fun getTransactionsByAccountAndDateRange(
        bankName: String,
        accountLast4: String,
        startDate: LocalDateTime,
        endDate: LocalDateTime
    ): Flow<List<TransactionEntity>>

    /**
     * Total transactions on an account, including soft-deleted ones. Used by
     * the account-merge confirmation dialog (#368) — must match
     * [mergeAccountTransactions]'s WHERE clause exactly, otherwise the dialog
     * would under-report the actual number of rows about to be moved for an
     * irreversible operation.
     */
    @Query("""
        SELECT COUNT(*) FROM transactions
        WHERE bank_name = :bankName
          AND account_number = :accountLast4
    """)
    suspend fun countByAccount(bankName: String, accountLast4: String): Int

    /**
     * Bulk re-target every transaction on [sourceBankName]/[sourceAccountLast4]
     * to [targetBankName]/[targetAccountLast4]. Used by the account-merge
     * feature (#368). Returns the row count actually updated.
     *
     * Includes soft-deleted rows on purpose: if the source account is
     * about to be removed, any trashed transactions on it would otherwise
     * orphan-point at an account that no longer exists, breaking a
     * future "restore from trash" flow.
     */
    @Query("""
        UPDATE transactions
        SET bank_name = :targetBankName,
            account_number = :targetAccountLast4,
            updated_at = :updatedAt
        WHERE bank_name = :sourceBankName
          AND account_number = :sourceAccountLast4
    """)
    suspend fun mergeAccountTransactions(
        sourceBankName: String,
        sourceAccountLast4: String,
        targetBankName: String,
        targetAccountLast4: String,
        updatedAt: LocalDateTime
    ): Int

    /** Select bank-owned legs, including manual destinations and paired legacy SMS rows. */
    @Transaction
    @Query("""
        WITH owned AS (
            SELECT * FROM transactions
            WHERE (bank_name = :bankName AND account_number = :sourceAccountLast4)
               OR id IN (SELECT transaction_id FROM account_balances
                         WHERE bank_name = :bankName AND account_last4 = :sourceAccountLast4)
        )
        SELECT DISTINCT candidate.id FROM transactions candidate
        WHERE (candidate.from_account = :sourceAccountLast4 OR candidate.to_account = :sourceAccountLast4)
          AND ((candidate.from_account = :sourceAccountLast4 AND candidate.from_bank_name = :bankName)
               OR (candidate.to_account = :sourceAccountLast4 AND candidate.to_bank_name = :bankName)
               OR candidate.id IN (SELECT id FROM owned)
               OR EXISTS (
                   SELECT 1 FROM owned seed
                   WHERE seed.transaction_type = 'TRANSFER' AND candidate.transaction_type = 'TRANSFER'
                     AND seed.reference IS NOT NULL AND TRIM(seed.reference) != ''
                     AND candidate.reference = seed.reference
                     AND candidate.currency = seed.currency AND CAST(candidate.amount AS REAL) = CAST(seed.amount AS REAL)
                     AND candidate.from_account IS seed.from_account AND candidate.to_account IS seed.to_account
                     AND julianday(candidate.date_time) BETWEEN julianday(seed.date_time, '-5 minutes') AND julianday(seed.date_time, '+5 minutes')
               ))
    """)
    suspend fun getAccountTransferLegRefIds(bankName: String, sourceAccountLast4: String): List<Long>

    @Query("""
        UPDATE transactions
        SET from_account = CASE WHEN from_account = :sourceAccountLast4 AND (from_bank_name IS NULL OR from_bank_name = :sourceBankName) THEN :targetAccountLast4 ELSE from_account END,
            to_account = CASE WHEN to_account = :sourceAccountLast4 AND (to_bank_name IS NULL OR to_bank_name = :sourceBankName) THEN :targetAccountLast4 ELSE to_account END,
            from_bank_name = CASE WHEN from_account = :sourceAccountLast4 AND (from_bank_name IS NULL OR from_bank_name = :sourceBankName) THEN :targetBankName ELSE from_bank_name END,
            to_bank_name = CASE WHEN to_account = :sourceAccountLast4 AND (to_bank_name IS NULL OR to_bank_name = :sourceBankName) THEN :targetBankName ELSE to_bank_name END,
            updated_at   = :updatedAt
        WHERE (from_account = :sourceAccountLast4 OR to_account = :sourceAccountLast4)
          AND id IN (:transactionIds)
    """)
    suspend fun retargetTransferLegRefs(
        transactionIds: List<Long>,
        sourceBankName: String,
        targetBankName: String,
        sourceAccountLast4: String,
        targetAccountLast4: String,
        updatedAt: LocalDateTime
    ): Int

    @Query("SELECT * FROM transactions WHERE reference = :reference AND is_deleted = 0 AND duplicate_of_id IS NULL LIMIT 1")
    suspend fun getTransactionByReference(reference: String): TransactionEntity?

    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE reference = :reference
        AND is_deleted = 0
        AND duplicate_of_id IS NULL
        ORDER BY date_time ASC
    """)
    suspend fun getTransactionsByReference(reference: String): List<TransactionEntity>

    // Amounts are stored as text with their scale ("640.00"), so these lookups compare them
    // as numbers: an SMS stating "640" has to find the row another wrote as "640.00" (#1548).
    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE is_deleted = 0
        AND duplicate_of_id IS NULL
        AND reference = :reference
        AND CAST(amount AS REAL) = CAST(:amount AS REAL)
        AND (transaction_type = :transactionType OR transfer_pair_id IS NOT NULL)
        AND currency = :currency
        AND date_time BETWEEN :startDate AND :endDate
        AND (:accountNumber IS NULL OR account_number = :accountNumber OR account_number IS NULL)
        ORDER BY date_time ASC
    """)
    suspend fun findPotentialDuplicatesByReference(
        reference: String,
        amount: BigDecimal,
        transactionType: TransactionType,
        currency: String,
        accountNumber: String?,
        startDate: LocalDateTime,
        endDate: LocalDateTime
    ): List<TransactionEntity>

    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE is_deleted = 0
        AND duplicate_of_id IS NULL
        AND reference GLOB '[0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9]'
        ORDER BY reference ASC, date_time ASC
    """)
    suspend fun findPotentialDuplicatesByReference(): List<TransactionEntity>

    /**
     * [getTransactionByAmountAndDate] including rows the user deleted: a charge
     * deleted after a notification booked it must still block the matching SMS
     * on a rescan, or it comes back.
     */
    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE duplicate_of_id IS NULL
        AND CAST(amount AS REAL) = CAST(:amount AS REAL)
        AND date_time BETWEEN :dateStart AND :dateEnd
    """)
    suspend fun getTransactionByAmountAndDateIncludingDeleted(
        amount: BigDecimal,
        dateStart: LocalDateTime,
        dateEnd: LocalDateTime
    ): List<TransactionEntity>

    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE is_deleted = 0
        AND duplicate_of_id IS NULL
        AND CAST(amount AS REAL) = CAST(:amount AS REAL)
        AND date_time BETWEEN :dateStart AND :dateEnd
    """)
    suspend fun getTransactionByAmountAndDate(
        amount: BigDecimal,
        dateStart: LocalDateTime,
        dateEnd: LocalDateTime
    ): List<TransactionEntity>

    /**
     * Live rows of [types] in [currency] from [from] up to (not including)
     * [before], newest first, minus [excludeId]: the history a repeat-charge
     * check scans. Merchant and amount compare loosely, so that's done by the
     * caller.
     */
    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE is_deleted = 0
          AND duplicate_of_id IS NULL
          AND currency = :currency
          AND transaction_type IN (:types)
          AND date_time >= :from
          AND date_time < :before
          AND id != :excludeId
        ORDER BY date_time DESC
    """)
    suspend fun getChargesInCurrencyBetween(
        currency: String,
        types: List<String>,
        from: LocalDateTime,
        before: LocalDateTime,
        excludeId: Long
    ): List<TransactionEntity>

    /**
     * Merchants the bank itself has charged for a subscription in [currency]:
     * live rows matched as recurring that came from an SMS or bank alert. Manual
     * entries and in-app "mark paid" rows carry no `sms_body`.
     */
    @Transaction
    @Query("SELECT DISTINCT merchant_name FROM transactions WHERE is_deleted = 0 AND duplicate_of_id IS NULL AND is_recurring = 1 AND sms_body IS NOT NULL AND currency = :currency")
    suspend fun getBankChargedRecurringMerchants(currency: String): List<String>

    @Query("""
        SELECT * FROM transactions
        WHERE is_deleted = 0
          AND duplicate_of_id IS NULL
          AND transaction_type IN ('EXPENSE', 'CREDIT')
          AND is_tag_reviewed = 0
        ORDER BY date_time DESC
    """)
    fun observeUnreviewedTagTransactions(): Flow<List<TransactionEntity>>

    @Query("""
        SELECT COUNT(*) FROM transactions
        WHERE is_deleted = 0
          AND duplicate_of_id IS NULL
          AND transaction_type IN ('EXPENSE', 'CREDIT')
          AND is_tag_reviewed = 0
    """)
    fun observeUnreviewedTagCount(): Flow<Int>

    @Query("""
        SELECT * FROM transactions
        WHERE is_deleted = 0
          AND duplicate_of_id IS NULL
          AND transaction_type IN ('EXPENSE', 'CREDIT')
          AND is_tag_reviewed = 0
          AND date_time >= :start
          AND date_time < :endExclusive
        ORDER BY date_time DESC
    """)
    suspend fun getUnreviewedTagTransactionsBetween(
        start: LocalDateTime,
        endExclusive: LocalDateTime
    ): List<TransactionEntity>

    @Query("UPDATE transactions SET is_tag_reviewed = 1 WHERE id IN (:ids)")
    suspend fun markTagsReviewedByIds(ids: List<Long>)

    @Query("""
        UPDATE transactions
        SET is_tag_reviewed = 1
        WHERE is_deleted = 0
          AND transaction_type IN ('EXPENSE', 'CREDIT')
          AND is_tag_reviewed = 0
          AND date_time >= :start
          AND date_time < :endExclusive
    """)
    suspend fun markTagsReviewedBetween(
        start: LocalDateTime,
        endExclusive: LocalDateTime
    )

    /**
     * Updates reimbursable tracking & reminder fields on a transaction. Intentionally allowed
     * even on frozen transactions (per user preference — tracking metadata does not alter
     * balances or accounting totals).
     */
    @Query(
        """
        UPDATE transactions
        SET reimbursable_amount = :amount,
            reimbursable_due_at = :dueAt,
            reimbursable_remind = :remind,
            updated_at = strftime('%Y-%m-%dT%H:%M:%f', 'now', 'localtime')
        WHERE id = :id
        """
    )
    suspend fun updateReimbursable(
        id: Long,
        amount: java.math.BigDecimal?,
        dueAt: LocalDateTime?,
        remind: Boolean
    )

    /** Active non-duplicate EXPENSE/CREDIT transactions with reimbursable reminders enabled. */
    @Query(
        """
        SELECT * FROM transactions
        WHERE is_deleted = 0
          AND duplicate_of_id IS NULL
          AND transaction_type IN ('EXPENSE', 'CREDIT')
          AND reimbursable_amount IS NOT NULL
          AND reimbursable_due_at IS NOT NULL
          AND reimbursable_remind = 1
        """
    )
    suspend fun getReimbursableWithReminders(): List<TransactionEntity>
}

/** A stored row's hash and bank. See [TransactionDao.getExistingHashes]. */
data class StoredHash(
    @androidx.room3.ColumnInfo(name = "transaction_hash") val hash: String,
    @androidx.room3.ColumnInfo(name = "bank_name") val bankName: String?,
)

/** See [TransactionDao.getImportMatchRows]. */
data class ImportMatchRow(
    @androidx.room3.ColumnInfo(name = "date_time") val dateTime: LocalDateTime,
    @androidx.room3.ColumnInfo(name = "merchant_name") val merchantName: String,
    val amount: java.math.BigDecimal,
    @androidx.room3.ColumnInfo(name = "transaction_type") val transactionType: com.pennywiseai.tracker.data.database.entity.TransactionType,
    val currency: String,
    @androidx.room3.ColumnInfo(name = "bank_name") val bankName: String?,
    @androidx.room3.ColumnInfo(name = "account_number") val accountNumber: String?,
)
