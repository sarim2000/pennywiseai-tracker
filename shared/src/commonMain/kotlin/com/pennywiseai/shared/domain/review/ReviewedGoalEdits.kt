package com.pennywiseai.shared.domain.review

import androidx.room3.withReadTransaction
import androidx.room3.withWriteTransaction
import com.pennywiseai.shared.data.SharedDataGraph
import com.pennywiseai.shared.data.SharedLedgerScope
import com.pennywiseai.shared.data.SharedProfileSelection
import com.pennywiseai.shared.data.local.dao.SharedGoalDao
import com.pennywiseai.shared.data.local.entity.SharedGoalContributionEntity
import com.pennywiseai.shared.data.local.entity.SharedGoalEntity
import com.pennywiseai.shared.data.util.currentTimeMillis
import com.pennywiseai.shared.domain.goals.SavingsGoals
import com.pennywiseai.shared.domain.money.PaydayLedger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

data class SharedReviewedGoalState(
    val id: Long?,
    val name: String,
    val targetMinor: Long,
    val currency: String,
    val alreadySavedMinor: Long,
    val savedMinor: Long,
    val dueEpochMillis: Long?,
    val dueDate: String?,
    val contributionCount: Int,
    /** Source transactions are kept if the goal and its contribution links are removed. */
    val linkedTransactionCount: Int,
    val isArchived: Boolean
)

class SharedReviewedGoalDraft internal constructor(
    val operation: String,
    val before: SharedReviewedGoalState?,
    val after: SharedReviewedGoalState?,
    internal val original: SharedGoalEntity?,
    internal val proposed: SharedGoalEntity?,
    internal val contributions: List<SharedGoalContributionEntity>,
    internal val scope: SharedLedgerScope,
    internal val selection: SharedProfileSelection,
    internal val zone: TimeZone
) {
    private val attempted = MutableStateFlow(false)
    internal fun beginApproval(): Boolean = attempted.compareAndSet(false, true)
}

/** Stages goal metadata under a profile and rechecks the same snapshots under Room's writer lock. */
class SharedReviewedGoalEdits internal constructor(
    private val scope: SharedLedgerScope,
    private val now: () -> Long = ::currentTimeMillis,
    private val timeZone: () -> TimeZone = { TimeZone.currentSystemDefault() }
) {
    @Throws(Exception::class)
    suspend fun prepare(operation: String, argumentsJson: String, defaultCurrency: String): SharedReviewedGoalDraft =
        withContext(Dispatchers.Default) {
            val input = parseGoalEdit(operation, argumentsJson)
            val selection = SharedDataGraph.currentSelection()
            check(isCurrent(selection)) { "The savings goal's ledger is no longer active." }
            val database = scope.graph().database
            val zone = timeZone()
            val time = now()
            val draft = database.withReadTransaction {
                val dao = database.goalDao()
                val original = input.id?.let { requireNotNull(dao.goal(it)) { "That savings goal was not found." } }
                val contributions = original?.let { dao.contributions(it.id) }.orEmpty()
                val proposed = input.propose(original, contributions, defaultCurrency, time, zone)
                if (requiresNameCheck(original, proposed)) {
                    require(!hasNameConflict(dao, checkNotNull(proposed))) { "A savings goal with that name already exists." }
                }
                SharedReviewedGoalDraft(
                    operation, original?.asReviewedState(contributions, zone), proposed?.asReviewedState(contributions, zone),
                    original, proposed, contributions, scope, selection, zone
                )
            }
            currentCoroutineContext().ensureActive()
            check(isCurrent(selection)) { "The savings goal's ledger is no longer active." }
            draft
        }

    @Throws(Exception::class)
    suspend fun apply(draft: SharedReviewedGoalDraft, isAuthorized: () -> Boolean): SharedReviewedPlanningResult =
        withContext(Dispatchers.Default) {
            fun canCommit() = draft.scope === scope && isCurrent(draft.selection) && isAuthorized()
            if (!canCommit() || !draft.beginApproval()) return@withContext SharedReviewedPlanningResult.STALE
            try {
                val database = scope.graph().database
                database.withWriteTransaction {
                    if (!canCommit()) return@withWriteTransaction SharedReviewedPlanningResult.STALE
                    val dao = database.goalDao()
                    val original = draft.original
                    val proposed = draft.proposed
                    if (original != null &&
                        (dao.goal(original.id) != original || dao.contributions(original.id) != draft.contributions)
                    ) return@withWriteTransaction SharedReviewedPlanningResult.STALE
                    if (requiresNameCheck(original, proposed) && hasNameConflict(dao, checkNotNull(proposed))) {
                        return@withWriteTransaction SharedReviewedPlanningResult.STALE
                    }
                    val time = now()
                    if (!stillValidDeadline(draft, time)) return@withWriteTransaction SharedReviewedPlanningResult.STALE
                    currentCoroutineContext().ensureActive()
                    if (!canCommit()) throw AuthorizationExpired()
                    when {
                        original == null -> dao.create(checkNotNull(proposed).copy(createdAtEpochMillis = time, updatedAtEpochMillis = time))
                        proposed == null -> dao.delete(original.id)
                        proposed == original -> return@withWriteTransaction SharedReviewedPlanningResult.UNCHANGED
                        else -> dao.update(
                            original.id, proposed.name, proposed.targetMinor, proposed.currency,
                            original.alreadySavedMinor, proposed.dueEpochMillis, time
                        )
                    }
                    currentCoroutineContext().ensureActive()
                    if (!canCommit()) throw AuthorizationExpired()
                    SharedReviewedPlanningResult.APPLIED
                }
            } catch (_: AuthorizationExpired) {
                SharedReviewedPlanningResult.STALE
            } catch (error: IllegalStateException) {
                if (!isCurrent(draft.selection)) SharedReviewedPlanningResult.STALE else throw error
            }
        }

    private fun isCurrent(selection: SharedProfileSelection): Boolean =
        selection.profileId == scope.profileId && scope.available &&
            SharedDataGraph.isCurrent(scope) && SharedDataGraph.currentSelection() === selection

    private fun stillValidDeadline(draft: SharedReviewedGoalDraft, time: Long): Boolean {
        val proposed = draft.proposed ?: return true
        val due = proposed.dueEpochMillis ?: return true
        if (due == draft.original?.dueEpochMillis) return true
        val zone = timeZone()
        return zone.id == draft.zone.id && PaydayLedger.today(due, zone) > PaydayLedger.today(time, zone)
    }

    private class AuthorizationExpired : IllegalStateException()
}

private const val CREATE_GOAL = "create_goal"
private const val UPDATE_GOAL = "update_goal"
private const val DELETE_GOAL = "delete_goal"

internal data class ReviewedGoalInput(
    val operation: String,
    val id: Long?,
    val name: String?,
    val target: String?,
    val currency: String?,
    val deadline: LocalDate?,
    val alreadySaved: String?
) {
    @OptIn(ExperimentalUuidApi::class)
    fun propose(
        original: SharedGoalEntity?,
        contributions: List<SharedGoalContributionEntity>,
        defaultCurrency: String,
        time: Long,
        zone: TimeZone
    ): SharedGoalEntity? {
        if (operation == DELETE_GOAL) return null
        val base = ReviewedPlanningMoney.storedCurrency(original?.currency ?: defaultCurrency)
        val requested = currency?.let(ReviewedPlanningMoney::storedCurrency)
        val code = if (requested == null || requested == base) base else ReviewedPlanningMoney.currency(requested)
        require(original == null || code == base || (original.alreadySavedMinor == 0L && contributions.isEmpty())) {
            "A goal with money set aside or recorded contributions must keep its currency."
        }
        val amount = target?.let { ReviewedPlanningMoney.minor(it, code, allowZero = false) }
            ?: requireNotNull(original?.targetMinor)
        val saved = original?.alreadySavedMinor ?: alreadySaved?.let { ReviewedPlanningMoney.minor(it, code, allowZero = true) } ?: 0L
        val today = PaydayLedger.today(time, zone)
        val oldDay = original?.dueEpochMillis?.let { PaydayLedger.today(it, zone) }
        val newDay = deadline ?: if (original == null) today.plus(1, DateTimeUnit.YEAR) else null
        require(newDay == null || newDay == oldDay || newDay > today) { "Pick a deadline after today." }
        val due = if (newDay == null || newDay == oldDay) original?.dueEpochMillis
        else newDay.atStartOfDayIn(zone).toEpochMilliseconds()
        val goalName = name ?: requireNotNull(original?.name)
        SavingsGoals.goalProblem(goalName, amount, code, saved)?.let { throw IllegalArgumentException(it) }
        val goal = original ?: SharedGoalEntity(
            uid = "reviewed-goal-${Uuid.random()}", name = goalName, targetMinor = amount, currency = code,
            createdAtEpochMillis = time, updatedAtEpochMillis = time
        )
        return goal.copy(name = goalName, targetMinor = amount, currency = code, alreadySavedMinor = saved, dueEpochMillis = due)
    }
}

internal fun parseGoalEdit(operation: String, json: String): ReviewedGoalInput {
    require(json.length <= 8_192) { "This proposal is too large." }
    val args = requireNotNull(Json.parseToJsonElement(json) as? JsonObject) { "Use named savings goal fields." }
    val allowed = when (operation) {
        CREATE_GOAL -> setOf("name", "target_amount", "currency", "deadline", "already_saved")
        UPDATE_GOAL -> setOf("id", "name", "target_amount", "currency", "deadline")
        DELETE_GOAL -> setOf("id")
        else -> throw IllegalArgumentException("This savings goal operation is unsupported.")
    }
    require(args.keys.all { it in allowed }) { "This proposal includes an unsupported savings goal field." }
    require(operation != UPDATE_GOAL || args.keys.any { it != "id" }) { "Choose a savings goal field to change." }
    val id = if (operation == CREATE_GOAL) null else requireNotNull(
        args.text("id")?.takeIf { it.length <= 19 && it.all { digit -> digit in '0'..'9' } }
            ?.toLongOrNull()?.takeIf { it > 0 }
    ) { "Use a goal ID from the list as text." }
    val name = args.text("name")?.also { name ->
        require(name.length <= 100 && name.any { !it.isWhitespace() && it.category != CharCategory.FORMAT } &&
            name.none { it.isISOControl() || (it.category == CharCategory.FORMAT && it != '\u200C' && it != '\u200D') }
        ) { "Use a goal name of at most 100 characters on one line." }
    }
    val target = args.text("target_amount")
    if (operation == CREATE_GOAL) require(name != null && target != null) { "Give the goal a name and a positive target." }
    val deadline = args.text("deadline")?.let {
        require(it.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}"))) { "Use a deadline as YYYY-MM-DD." }
        requireNotNull(runCatching { LocalDate.parse(it) }.getOrNull()) { "Use a valid deadline as YYYY-MM-DD." }
    }
    return ReviewedGoalInput(operation, id, name, target, args.text("currency"), deadline, args.text("already_saved"))
}

private fun JsonObject.text(key: String): String? {
    val value = this[key] ?: return null
    val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
    require(!text.isNullOrEmpty()) { "Supply a nonempty value as text." }
    return text
}

private fun requiresNameCheck(original: SharedGoalEntity?, proposed: SharedGoalEntity?): Boolean =
    proposed != null && original?.name != proposed.name

private suspend fun hasNameConflict(dao: SharedGoalDao, proposed: SharedGoalEntity): Boolean =
    dao.goals().any { !it.isArchived && it.id != proposed.id && it.name.equals(proposed.name, ignoreCase = true) }

private fun SharedGoalEntity.asReviewedState(
    contributions: List<SharedGoalContributionEntity>,
    zone: TimeZone
): SharedReviewedGoalState {
    val saved = SavingsGoals.savedMinor(alreadySavedMinor, contributions.map { it.amountMinor })
    require(SavingsGoals.savedProblem(saved) == null) { "The goal's saved amount is unavailable." }
    return SharedReviewedGoalState(
        id.takeIf { it > 0 }, name, targetMinor, currency, alreadySavedMinor, checkNotNull(saved), dueEpochMillis,
        dueEpochMillis?.let { PaydayLedger.today(it, zone).toString() }, contributions.size,
        contributions.mapNotNull { it.transactionId }.distinct().size, isArchived
    )
}
