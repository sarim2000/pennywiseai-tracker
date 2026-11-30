package com.pennywiseai.shared.data.local.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.Query
import androidx.room3.Transaction
import com.pennywiseai.shared.data.backup.SharedBackupTables
import com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity
import com.pennywiseai.shared.data.local.entity.SharedBudgetCategoryEntity
import com.pennywiseai.shared.data.local.entity.SharedBudgetEntity
import com.pennywiseai.shared.data.local.entity.SharedCategoryEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity

// Under SQLite's oldest bound-parameter limit (999).
private const val HASH_CHUNK = 500

/** Reads and replaces the four backed-up collections, each in one transaction. */
@Dao
abstract class SharedBackupDao {
    /** One consistent read, so an SMS landing mid-export can't leave the file half old, half new. */
    @Transaction
    internal open suspend fun read(): SharedBackupTables {
        val limits = budgetCategories().groupBy { it.budgetId }
        return SharedBackupTables(
            categories = categories(),
            // Only an account that is still manual keeps its opening: one with an SMS balance as well
            // must come back as reported, not as one the app re-derives.
            accounts = latestBalances().map {
                if (it.openingBalanceMinor != null && reportedRows(it.bankName, it.accountLast4) > 0) it.copy(openingBalanceMinor = null) else it
            },
            budgets = budgets().map { it to limits[it.id].orEmpty() },
            transactions = transactions()
        )
    }

    /**
     * Replaces categories, account balances, budgets and transactions with [tables]. Any failing
     * row throws and rolls the whole restore back, so the database is either the backup or as it was.
     */
    @Transaction
    internal open suspend fun replace(tables: SharedBackupTables) {
        deleteLiveTransactions()
        // A deleted SMS row stays as a marker, so the same SMS isn't imported again. The backup
        // wins where it brings that row back.
        tables.transactions.mapNotNull { it.transactionHash }.chunked(HASH_CHUNK).forEach { deleteDeletedWithHash(it) }
        deleteBudgetCategories()
        deleteBudgets()
        deleteBalances()
        deleteCategories()
        insertCategories(tables.categories)
        insertBalances(tables.accounts)
        tables.budgets.forEach { (budget, limits) ->
            val budgetId = insertBudget(budget)
            insertBudgetCategories(limits.map { it.copy(budgetId = budgetId) })
        }
        insertTransactions(tables.transactions)
    }

    @Query("SELECT * FROM shared_categories ORDER BY display_order ASC, name ASC")
    protected abstract suspend fun categories(): List<SharedCategoryEntity>

    // Each account's latest snapshot, the newer id winning a tie on time, so the file holds one row per account.
    @Query("""
        SELECT * FROM shared_account_balances b
        WHERE b.id = (
            SELECT b2.id FROM shared_account_balances b2
            WHERE b2.bank_name = b.bank_name AND b2.account_last4 = b.account_last4
            ORDER BY b2.timestamp_epoch_millis DESC, b2.id DESC
            LIMIT 1
        )
        ORDER BY b.bank_name, b.account_last4
    """)
    protected abstract suspend fun latestBalances(): List<SharedAccountBalanceEntity>

    @Query("""
        SELECT COUNT(*) FROM shared_account_balances
        WHERE bank_name = :bankName AND account_last4 = :accountLast4 AND opening_balance_minor IS NULL
    """)
    protected abstract suspend fun reportedRows(bankName: String, accountLast4: String): Int

    @Query("SELECT * FROM shared_budgets ORDER BY updated_at_epoch_millis DESC")
    protected abstract suspend fun budgets(): List<SharedBudgetEntity>

    @Query("SELECT * FROM shared_budget_categories")
    protected abstract suspend fun budgetCategories(): List<SharedBudgetCategoryEntity>

    @Query("SELECT * FROM shared_transactions WHERE is_deleted = 0 ORDER BY occurred_at_epoch_millis DESC")
    protected abstract suspend fun transactions(): List<SharedTransactionEntity>

    // Soft-deleted rows with a hash stay: SMS and statement import read them as "the user removed this".
    @Query("DELETE FROM shared_transactions WHERE is_deleted = 0 OR transaction_hash IS NULL")
    protected abstract suspend fun deleteLiveTransactions()

    @Query("DELETE FROM shared_transactions WHERE is_deleted = 1 AND transaction_hash IN (:hashes)")
    protected abstract suspend fun deleteDeletedWithHash(hashes: List<String>)

    @Query("DELETE FROM shared_budget_categories")
    protected abstract suspend fun deleteBudgetCategories()

    @Query("DELETE FROM shared_budgets")
    protected abstract suspend fun deleteBudgets()

    @Query("DELETE FROM shared_account_balances")
    protected abstract suspend fun deleteBalances()

    @Query("DELETE FROM shared_categories")
    protected abstract suspend fun deleteCategories()

    // Plain inserts (ABORT): a duplicate name, hash or limit fails the restore instead of overwriting.
    @Insert
    protected abstract suspend fun insertCategories(rows: List<SharedCategoryEntity>)

    @Insert
    protected abstract suspend fun insertBalances(rows: List<SharedAccountBalanceEntity>)

    @Insert
    protected abstract suspend fun insertBudget(row: SharedBudgetEntity): Long

    @Insert
    protected abstract suspend fun insertBudgetCategories(rows: List<SharedBudgetCategoryEntity>)

    @Insert
    protected abstract suspend fun insertTransactions(rows: List<SharedTransactionEntity>)
}
