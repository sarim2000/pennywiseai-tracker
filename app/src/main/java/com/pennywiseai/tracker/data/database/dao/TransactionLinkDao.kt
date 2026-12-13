package com.pennywiseai.tracker.data.database.dao

import androidx.room3.Dao
import androidx.room3.Delete
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionLinkEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TransactionLinkDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLink(link: TransactionLinkEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLinks(links: List<TransactionLinkEntity>): List<Long>

    @Delete
    suspend fun deleteLink(link: TransactionLinkEntity)

    @Query("DELETE FROM transaction_links WHERE id = :linkId")
    suspend fun deleteLinkById(linkId: Long)

    @Query("SELECT * FROM transaction_links WHERE id = :linkId LIMIT 1")
    suspend fun getLinkByIdSync(linkId: Long): TransactionLinkEntity?

    @Query("DELETE FROM transaction_links")
    suspend fun deleteAllLinks()

    @Query("DELETE FROM transaction_links WHERE expense_id = :expenseId AND income_id = :incomeId")
    suspend fun unlink(expenseId: Long, incomeId: Long)

    @Query("SELECT * FROM transaction_links WHERE expense_id = :expenseId")
    fun getLinksForExpense(expenseId: Long): Flow<List<TransactionLinkEntity>>

    @Query("SELECT * FROM transaction_links WHERE expense_id = :expenseId")
    suspend fun getLinksForExpenseSync(expenseId: Long): List<TransactionLinkEntity>

    @Query("SELECT * FROM transaction_links WHERE income_id = :incomeId")
    fun getLinksForIncome(incomeId: Long): Flow<List<TransactionLinkEntity>>

    @Query("SELECT * FROM transaction_links WHERE income_id = :incomeId")
    suspend fun getLinksForIncomeSync(incomeId: Long): List<TransactionLinkEntity>

    @Query("SELECT * FROM transaction_links")
    fun getAllLinks(): Flow<List<TransactionLinkEntity>>

    @Query("SELECT * FROM transaction_links")
    suspend fun getAllLinksSync(): List<TransactionLinkEntity>

    @Query("""
        SELECT * FROM transactions 
        WHERE id IN (SELECT income_id FROM transaction_links WHERE expense_id = :expenseId)
        AND is_deleted = 0
        AND duplicate_of_id IS NULL
        ORDER BY date_time DESC
    """)
    fun getLinkedIncomes(expenseId: Long): Flow<List<TransactionEntity>>

    @Query("""
        SELECT * FROM transactions 
        WHERE id IN (SELECT expense_id FROM transaction_links WHERE income_id = :incomeId)
        AND is_deleted = 0
        AND duplicate_of_id IS NULL
        ORDER BY date_time DESC
    """)
    fun getLinkedExpenses(incomeId: Long): Flow<List<TransactionEntity>>
}
