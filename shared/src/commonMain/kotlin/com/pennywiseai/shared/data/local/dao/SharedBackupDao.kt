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

/** Reads and replaces the four backed-up collections, each in one transaction. */
@Dao
abstract class SharedBackupDao {
    /** One consistent read, so an SMS landing mid-export can't leave the file half old, half new. */
    @Transaction
    internal open suspend fun read(): SharedBackupTables {
        val limits = budgetCategories().groupBy { it.budgetId }
        return SharedBackupTables(
            categories = categories(),
            accounts = latestBalances(),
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
        deleteTransactions()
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

    // Each account's latest snapshot, as the Accounts screen shows it.
    @Query("""
        SELECT b.* FROM shared_account_balances b
        INNER JOIN (
            SELECT bank_name, account_last4, MAX(timestamp_epoch_millis) AS max_ts
            FROM shared_account_balances
            GROUP BY bank_name, account_last4
        ) latest ON b.bank_name = latest.bank_name
            AND b.account_last4 = latest.account_last4
            AND b.timestamp_epoch_millis = latest.max_ts
        ORDER BY b.bank_name
    """)
    protected abstract suspend fun latestBalances(): List<SharedAccountBalanceEntity>

    @Query("SELECT * FROM shared_budgets ORDER BY updated_at_epoch_millis DESC")
    protected abstract suspend fun budgets(): List<SharedBudgetEntity>

    @Query("SELECT * FROM shared_budget_categories")
    protected abstract suspend fun budgetCategories(): List<SharedBudgetCategoryEntity>

    @Query("SELECT * FROM shared_transactions WHERE is_deleted = 0 ORDER BY occurred_at_epoch_millis DESC")
    protected abstract suspend fun transactions(): List<SharedTransactionEntity>

    // Soft-deleted rows go too: the backup is the whole ledger, and a stale hash would block a restored one.
    @Query("DELETE FROM shared_transactions")
    protected abstract suspend fun deleteTransactions()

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
