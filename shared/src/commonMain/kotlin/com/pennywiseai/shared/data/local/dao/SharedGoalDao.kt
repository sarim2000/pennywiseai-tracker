package com.pennywiseai.shared.data.local.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Update
import com.pennywiseai.shared.data.local.entity.SharedGoalContributionEntity
import com.pennywiseai.shared.data.local.entity.SharedGoalEntity
import com.pennywiseai.shared.domain.goals.InvalidGoalException
import com.pennywiseai.shared.domain.goals.SavingsGoals

/**
 * Savings goals and what was put toward them. Each write is one transaction that checks the goal
 * still adds up ([SavingsGoals]) before it commits, so a refused write leaves nothing behind.
 * Nothing here touches transactions or account balances.
 */
@Dao
abstract class SharedGoalDao {
    @Query("SELECT * FROM shared_goals ORDER BY is_archived ASC, created_at_epoch_millis DESC, id DESC")
    abstract suspend fun goals(): List<SharedGoalEntity>

    @Query("SELECT * FROM shared_goals WHERE id = :id")
    abstract suspend fun goal(id: Long): SharedGoalEntity?

    @Query("SELECT * FROM shared_goal_contributions ORDER BY occurred_at_epoch_millis DESC, id DESC")
    abstract suspend fun allContributions(): List<SharedGoalContributionEntity>

    @Query("SELECT * FROM shared_goal_contributions WHERE goal_id = :goalId ORDER BY occurred_at_epoch_millis DESC, id DESC")
    abstract suspend fun contributions(goalId: Long): List<SharedGoalContributionEntity>

    /** Every goal with its contributions, newest first, read together so each sum is in its goal's currency. */
    @Transaction
    internal open suspend fun goalsWithContributions(): List<Pair<SharedGoalEntity, List<SharedGoalContributionEntity>>> {
        val byGoal = allContributions().groupBy { it.goalId }
        return goals().map { it to byGoal[it.id].orEmpty() }
    }

    /** One goal with its contributions, newest first, read together. Null when the goal is gone. */
    @Transaction
    internal open suspend fun goalWithContributions(id: Long): Pair<SharedGoalEntity, List<SharedGoalContributionEntity>>? {
        val goal = goal(id) ?: return null
        return goal to contributions(id)
    }

    /** A new goal's id. A [SharedGoalEntity.uid] saved before is not saved again: its goal's id comes back. */
    @Transaction
    internal open suspend fun create(goal: SharedGoalEntity): Long {
        goalByUid(goal.uid)?.let { return it.id }
        SavingsGoals.goalProblem(goal.name, goal.targetMinor, goal.currency, goal.alreadySavedMinor)?.let { throw InvalidGoalException(it) }
        return insertGoal(goal.copy(id = 0L, name = goal.name.trim(), currency = goal.currency.trim().uppercase()))
    }

    /** Rewrites the goal's own fields; its contributions and archive state stay. */
    @Transaction
    internal open suspend fun update(
        id: Long,
        name: String,
        targetMinor: Long,
        currency: String,
        alreadySavedMinor: Long,
        dueEpochMillis: Long?,
        nowEpochMillis: Long
    ) {
        val goal = goal(id) ?: throw InvalidGoalException(GOAL_GONE)
        SavingsGoals.goalProblem(name, targetMinor, currency, alreadySavedMinor)?.let { throw InvalidGoalException(it) }
        val code = currency.trim().uppercase()
        // Contributions are in the goal's currency; re-labelling them would change what they are.
        if (code != goal.currency && countContributions(id) > 0) {
            throw InvalidGoalException("This goal has money in ${goal.currency}, so its currency can't change.")
        }
        updateGoal(
            goal.copy(
                name = name.trim(),
                targetMinor = targetMinor,
                currency = code,
                alreadySavedMinor = alreadySavedMinor,
                dueEpochMillis = dueEpochMillis,
                updatedAtEpochMillis = nowEpochMillis
            )
        )
        checkSaved(id)
    }

    @Query("UPDATE shared_goals SET is_archived = :archived, updated_at_epoch_millis = :nowEpochMillis WHERE id = :id")
    abstract suspend fun setArchived(id: Long, archived: Boolean, nowEpochMillis: Long): Int

    /** Deletes the goal and everything put toward it. Deleting it again changes nothing. */
    @Transaction
    internal open suspend fun delete(id: Long) {
        // Removed here, not left to the cascade.
        deleteContributionsOf(id)
        deleteGoal(id)
    }

    /**
     * Puts [row]'s amount (in [currency]) toward its goal; a negative amount takes money back out.
     * Refused in another currency, on an archived goal, or when it would leave less than nothing
     * saved. A [SharedGoalContributionEntity.uid] saved before is not saved again.
     */
    @Transaction
    internal open suspend fun addContribution(row: SharedGoalContributionEntity, currency: String) {
        if (contributionByUid(row.uid) != null) return
        val goal = goal(row.goalId) ?: throw InvalidGoalException(GOAL_GONE)
        SavingsGoals.contributionProblem(goal.currency, row.amountMinor, currency)?.let { throw InvalidGoalException(it) }
        if (goal.isArchived) throw InvalidGoalException("This goal is archived. Restore it to add money.")
        insertContribution(row.copy(id = 0L))
        checkSaved(goal.id)
    }

    /** Removes one contribution, unless the goal would be left with less than nothing saved. */
    @Transaction
    internal open suspend fun deleteContribution(id: Long) {
        val goalId = goalIdOfContribution(id) ?: return
        deleteContributionRow(id)
        checkSaved(goalId)
    }

    private suspend fun checkSaved(goalId: Long) {
        val goal = goal(goalId) ?: return
        val saved = SavingsGoals.savedMinor(goal.alreadySavedMinor, contributions(goalId).map { it.amountMinor })
        // Throwing rolls the whole write back.
        SavingsGoals.savedProblem(saved)?.let { throw InvalidGoalException(it) }
    }

    @Query("SELECT * FROM shared_goals WHERE uid = :uid")
    protected abstract suspend fun goalByUid(uid: String): SharedGoalEntity?

    @Query("SELECT * FROM shared_goal_contributions WHERE uid = :uid")
    internal abstract suspend fun contributionByUid(uid: String): SharedGoalContributionEntity?

    @Query("UPDATE shared_goal_contributions SET transaction_id = NULL WHERE id = :id")
    internal abstract suspend fun unlinkContribution(id: Long)

    @Query("SELECT goal_id FROM shared_goal_contributions WHERE id = :id")
    protected abstract suspend fun goalIdOfContribution(id: Long): Long?

    @Query("SELECT COUNT(*) FROM shared_goal_contributions WHERE goal_id = :goalId")
    protected abstract suspend fun countContributions(goalId: Long): Int

    @Insert
    protected abstract suspend fun insertGoal(goal: SharedGoalEntity): Long

    @Update
    protected abstract suspend fun updateGoal(goal: SharedGoalEntity)

    @Insert
    protected abstract suspend fun insertContribution(row: SharedGoalContributionEntity): Long

    @Query("DELETE FROM shared_goals WHERE id = :id")
    protected abstract suspend fun deleteGoal(id: Long)

    @Query("DELETE FROM shared_goal_contributions WHERE goal_id = :goalId")
    protected abstract suspend fun deleteContributionsOf(goalId: Long)

    @Query("DELETE FROM shared_goal_contributions WHERE id = :id")
    protected abstract suspend fun deleteContributionRow(id: Long)

    private companion object {
        const val GOAL_GONE = "This goal was deleted."
    }
}
