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
import com.pennywiseai.shared.data.local.entity.SharedGoalContributionEntity
import com.pennywiseai.shared.data.local.entity.SharedGoalEntity
import com.pennywiseai.shared.data.local.entity.SharedLoanEntity
import com.pennywiseai.shared.data.local.entity.SharedLoanPaymentEntity
import com.pennywiseai.shared.data.local.entity.SharedTagEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionSplitEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionTagEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionTagName
import com.pennywiseai.shared.data.local.entity.SharedTripEntity
import com.pennywiseai.shared.data.local.entity.SharedTripMemberEntity
import com.pennywiseai.shared.data.local.entity.SharedTripMemberUid
import com.pennywiseai.shared.data.model.SharedTransactionSplit
import com.pennywiseai.shared.domain.goals.InvalidGoalException
import com.pennywiseai.shared.domain.goals.SavingsGoals
import com.pennywiseai.shared.domain.loans.InvalidLoanException
import com.pennywiseai.shared.domain.loans.Loans
import com.pennywiseai.shared.domain.money.InvalidSplitException
import com.pennywiseai.shared.domain.money.TransactionSplits
import com.pennywiseai.shared.domain.tags.Tags
import com.pennywiseai.shared.domain.trips.InvalidTripException
import com.pennywiseai.shared.domain.trips.Trips

// Under SQLite's oldest bound-parameter limit (999).
private const val HASH_CHUNK = 500

/** Reads and replaces the backed-up collections (transactions with their split parts, tags and trip, goals with their contributions, loans with their payments, trips), each in one transaction. */
@Dao
abstract class SharedBackupDao {
    /** One consistent read, so an SMS landing mid-export can't leave the file half old, half new. */
    @Transaction
    internal open suspend fun read(): SharedBackupTables {
        val limits = budgetCategories().groupBy { it.budgetId }
        val transactions = transactions()
        val parts = liveSplits().groupBy { it.transactionId }
        val tags = tagNames().groupBy({ it.transactionId }, { it.name })
        val tripOf = tripMemberUids().associate { it.transactionId to it.uid }
        val contributions = goalContributions().groupBy { it.goalId }
        val payments = loanPayments().groupBy { it.loanId }
        return SharedBackupTables(
            categories = categories(),
            // The latest row's opening says whether the account is manual (SharedLedgerDao), so it goes as is.
            accounts = latestBalances(),
            budgets = budgets().map { it to limits[it.id].orEmpty() },
            transactions = transactions,
            transactionSplits = transactions.map { parts[it.id].orEmpty() },
            transactionTags = transactions.map { tags[it.id].orEmpty() },
            transactionTrips = transactions.map { tripOf[it.id] },
            trips = trips(),
            goals = goals().map { it to contributions[it.id].orEmpty() },
            loans = loans().map { it to payments[it.id].orEmpty() }
        )
    }

    /**
     * Replaces categories, account balances, budgets, transactions and (when [tables] has them)
     * goals, loans and trips with [tables]. Any failing
     * row throws and rolls the whole restore back, so the database is either the backup or as it was.
     */
    @Transaction
    internal open suspend fun replace(tables: SharedBackupTables) {
        // A split that doesn't add up to its row is a damaged file: refuse it before writing anything.
        tables.transactions.forEachIndexed { i, row ->
            val parts = tables.transactionSplits.getOrNull(i).orEmpty().map { SharedTransactionSplit(it.category, it.amountMinor) }
            TransactionSplits.problem(row.amountMinor, parts)?.let { throw InvalidSplitException(it) }
        }
        // So is half a transfer, or two legs that don't move the same money one way.
        tables.transactions.filter { it.transferPairId != null }.groupBy { it.transferPairId }.values.forEach { legs ->
            val from = legs.singleOrNull { !it.isTransferIn }
            val to = legs.singleOrNull { it.isTransferIn }
            if (legs.size != 2 || from == null || to == null || from.amountMinor != to.amountMinor ||
                !from.currency.equals(to.currency, ignoreCase = true)
            ) {
                throw InvalidTransferException("A transfer in this backup is missing a side")
            }
        }
        // So is a goal that couldn't be saved as it is, or one left with less than nothing saved.
        tables.goals?.forEach { (goal, contributions) ->
            SavingsGoals.goalProblem(goal.name, goal.targetMinor, goal.currency, goal.alreadySavedMinor)?.let { throw InvalidGoalException(it) }
            if (contributions.any { it.amountMinor == 0L }) throw InvalidGoalException("A goal in this backup has an empty contribution")
            val saved = SavingsGoals.savedMinor(goal.alreadySavedMinor, contributions.map { it.amountMinor })
            SavingsGoals.savedProblem(saved)?.let { throw InvalidGoalException(it) }
        }
        // And a loan that couldn't be saved as it is, or one paid back past its amount.
        tables.loans?.forEach { (loan, payments) ->
            Loans.loanProblem(loan.personName, loan.direction, loan.amountMinor, loan.currency)?.let { throw InvalidLoanException(it) }
            if (payments.any { it.amountMinor <= 0L }) throw InvalidLoanException("A loan in this backup has an empty payment")
            Loans.remainingProblem(Loans.remainingMinor(loan.amountMinor, payments.map { it.amountMinor }))?.let { throw InvalidLoanException(it) }
        }
        // And a trip that couldn't be saved as it is, or a row in a trip the file doesn't have.
        // A file with no trips list at all can't name a trip either.
        tables.trips.orEmpty().forEach { Trips.tripProblem(it.name, it.startEpochMillis, it.endEpochMillis)?.let { problem -> throw InvalidTripException(problem) } }
        val tripUids = tables.trips.orEmpty().map { it.uid }.toSet()
        if (tables.transactionTrips.any { it != null && it !in tripUids }) throw InvalidTripException("A transaction in this backup is in a trip it doesn't have")
        // Every part, tag link and trip link hangs off a transaction this replaces (or off a
        // deleted marker, which has none to count). Removed here, not left to the cascade. Tags go
        // with their rows.
        deleteSplits()
        deleteTagLinks()
        deleteTags()
        deleteTripMembers()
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
        val ids = insertTransactions(tables.transactions)
        tables.transactionSplits.forEachIndexed { i, parts ->
            if (parts.isNotEmpty()) insertSplits(parts.map { it.copy(id = 0, transactionId = ids[i]) })
        }
        // One tag per name across the file, the first spelling kept.
        val tagIds = mutableMapOf<String, Long>()
        tables.transactionTags.forEachIndexed { i, names ->
            Tags.distinct(names).forEach { name ->
                val key = Tags.key(name) ?: return@forEach
                val tagId = tagIds.getOrPut(key) { insertTag(SharedTagEntity(name = name, nameKey = key, createdAtEpochMillis = tables.transactions[i].createdAtEpochMillis)) }
                insertTagLink(SharedTransactionTagEntity(transactionId = ids[i], tagId = tagId))
            }
        }
        // A backup made before trips has none to say: the trips here stay, with no rows.
        tables.trips?.let { trips ->
            deleteTrips()
            val tripIds = trips.associate { it.uid to insertTrip(it.copy(id = 0)) }
            tables.transactionTrips.forEachIndexed { i, uid ->
                val tripId = uid?.let { tripIds[it] } ?: return@forEachIndexed
                // A transfer isn't spending, so it is in no trip.
                if (Trips.canJoin(tables.transactions[i].transactionType)) insertTripMember(SharedTripMemberEntity(ids[i], tripId))
            }
        }
        // A backup made before goals has none to say: the goals here stay.
        tables.goals?.let { goals ->
            // Contributions first, not left to the cascade.
            deleteGoalContributions()
            deleteGoals()
            goals.forEach { (goal, contributions) ->
                val goalId = insertGoal(goal.copy(id = 0))
                if (contributions.isNotEmpty()) insertGoalContributions(contributions.map { it.copy(id = 0, goalId = goalId) })
            }
        }
        // The same for loans.
        tables.loans?.let { loans ->
            // Payments first, not left to the cascade.
            deleteLoanPayments()
            deleteLoans()
            loans.forEach { (loan, payments) ->
                val loanId = insertLoan(loan.copy(id = 0))
                if (payments.isNotEmpty()) insertLoanPayments(payments.map { it.copy(id = 0, loanId = loanId) })
            }
        }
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

    @Query("SELECT * FROM shared_budgets ORDER BY updated_at_epoch_millis DESC")
    protected abstract suspend fun budgets(): List<SharedBudgetEntity>

    @Query("SELECT * FROM shared_budget_categories")
    protected abstract suspend fun budgetCategories(): List<SharedBudgetCategoryEntity>

    @Query("SELECT * FROM shared_transactions WHERE is_deleted = 0 ORDER BY occurred_at_epoch_millis DESC")
    protected abstract suspend fun transactions(): List<SharedTransactionEntity>

    @Query(
        """
        SELECT s.* FROM shared_transaction_splits s
        INNER JOIN shared_transactions t ON t.id = s.transaction_id
        WHERE t.is_deleted = 0
        ORDER BY s.id
    """
    )
    protected abstract suspend fun liveSplits(): List<SharedTransactionSplitEntity>

    @Query("SELECT * FROM shared_goals ORDER BY created_at_epoch_millis DESC, id DESC")
    protected abstract suspend fun goals(): List<SharedGoalEntity>

    @Query("SELECT * FROM shared_goal_contributions ORDER BY occurred_at_epoch_millis ASC, id ASC")
    protected abstract suspend fun goalContributions(): List<SharedGoalContributionEntity>

    @Query("DELETE FROM shared_goal_contributions")
    protected abstract suspend fun deleteGoalContributions()

    @Query("DELETE FROM shared_goals")
    protected abstract suspend fun deleteGoals()

    @Insert
    protected abstract suspend fun insertGoal(row: SharedGoalEntity): Long

    @Insert
    protected abstract suspend fun insertGoalContributions(rows: List<SharedGoalContributionEntity>)

    @Query("SELECT * FROM shared_loans ORDER BY created_at_epoch_millis DESC, id DESC")
    protected abstract suspend fun loans(): List<SharedLoanEntity>

    @Query("SELECT * FROM shared_loan_payments ORDER BY occurred_at_epoch_millis ASC, id ASC")
    protected abstract suspend fun loanPayments(): List<SharedLoanPaymentEntity>

    @Query("DELETE FROM shared_loan_payments")
    protected abstract suspend fun deleteLoanPayments()

    @Query("DELETE FROM shared_loans")
    protected abstract suspend fun deleteLoans()

    @Insert
    protected abstract suspend fun insertLoan(row: SharedLoanEntity): Long

    @Insert
    protected abstract suspend fun insertLoanPayments(rows: List<SharedLoanPaymentEntity>)

    @Query("DELETE FROM shared_transaction_splits")
    protected abstract suspend fun deleteSplits()

    @Query(
        """
        SELECT x.transaction_id AS transaction_id, t.name AS name FROM shared_transaction_tags x
        INNER JOIN shared_tags t ON t.id = x.tag_id
        ORDER BY t.name_key
    """
    )
    protected abstract suspend fun tagNames(): List<SharedTransactionTagName>

    @Query("DELETE FROM shared_transaction_tags")
    protected abstract suspend fun deleteTagLinks()

    @Query("DELETE FROM shared_tags")
    protected abstract suspend fun deleteTags()

    @Insert
    protected abstract suspend fun insertTag(row: SharedTagEntity): Long

    @Insert
    protected abstract suspend fun insertTagLink(row: SharedTransactionTagEntity)

    @Query("SELECT * FROM shared_transaction_groups ORDER BY created_at_epoch_millis DESC, id DESC")
    protected abstract suspend fun trips(): List<SharedTripEntity>

    @Query(
        """
        SELECT m.transaction_id AS transaction_id, g.uid AS uid FROM shared_transaction_group_members m
        INNER JOIN shared_transaction_groups g ON g.id = m.group_id
    """
    )
    protected abstract suspend fun tripMemberUids(): List<SharedTripMemberUid>

    @Query("DELETE FROM shared_transaction_group_members")
    protected abstract suspend fun deleteTripMembers()

    @Query("DELETE FROM shared_transaction_groups")
    protected abstract suspend fun deleteTrips()

    @Insert
    protected abstract suspend fun insertTrip(row: SharedTripEntity): Long

    @Insert
    protected abstract suspend fun insertTripMember(row: SharedTripMemberEntity)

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
    protected abstract suspend fun insertTransactions(rows: List<SharedTransactionEntity>): List<Long>

    @Insert
    protected abstract suspend fun insertSplits(rows: List<SharedTransactionSplitEntity>)
}
