package com.pennywiseai.tracker.data.repository

import android.util.Log
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.dao.RecurringTransactionDao
import com.pennywiseai.tracker.data.database.entity.RecurringTransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.demo.DemoDataStore
import com.pennywiseai.tracker.data.demo.DemoModeManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import java.math.BigDecimal
import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton

/**
 * CRUD + scheduled materialisation for recurring / scheduled manual (cash)
 * transaction templates (#706).
 *
 * A template has no SMS behind it — it exists so a user can schedule cash /
 * manual spend (rent, allowance, a weekly cleaner) to be created automatically.
 * [materializeDue] is the scheduler entry point: the daily
 * [com.pennywiseai.tracker.worker.RecurringTransactionWorker] calls it, and it
 * inserts a real [TransactionEntity] for every due active template — reusing
 * [AccountBalanceRepository] so a linked funding account's balance moves the
 * same way a hand-entered transaction's would — then advances each template's
 * `nextDueDate` past today.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class RecurringTransactionRepository @Inject constructor(
    private val dao: RecurringTransactionDao,
    private val database: PennyWiseDatabase,
    private val accountBalanceRepository: AccountBalanceRepository,
    private val demoModeManager: DemoModeManager? = null,
    private val demoDataStore: DemoDataStore? = null
) {
    /** Compatibility constructor for unit tests. */
    constructor(
        dao: RecurringTransactionDao,
        database: PennyWiseDatabase,
        accountBalanceRepository: AccountBalanceRepository
    ) : this(dao, database, accountBalanceRepository, null, null)

    companion object {
        private const val TAG = "RecurringTxnRepository"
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

    fun getAll(): Flow<List<RecurringTransactionEntity>> = withDemoBranch(
        demoFlow = { demoDataStore!!.recurringTransactions },
        realFlow = { dao.getAll() }
    )

    fun getActive(): Flow<List<RecurringTransactionEntity>> = withDemoBranch(
        demoFlow = { demoDataStore!!.recurringTransactions.map { list -> list.filter { it.isActive } } },
        realFlow = { dao.getActive() }
    )

    suspend fun getById(id: Long): RecurringTransactionEntity? {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.recurringTransactions.value.firstOrNull { it.id == id }
        }
        return dao.getById(id)
    }

    suspend fun insert(recurring: RecurringTransactionEntity): Long = dao.insert(recurring)

    suspend fun update(recurring: RecurringTransactionEntity) =
        dao.update(recurring.copy(updatedAt = LocalDateTime.now()))

    suspend fun delete(recurring: RecurringTransactionEntity) = dao.delete(recurring)

    suspend fun deleteById(id: Long) = dao.deleteById(id)

    /**
     * Materialise every due active template into a real transaction and advance
     * its schedule. Returns the number of transactions actually created.
     *
     * Double-insertion is guarded two ways, both belt-and-suspenders:
     *  1. Each template's insert + date-advance run inside ONE Room transaction,
     *     so a template whose `nextDueDate` we advance past today can't be
     *     returned by `getDue` again on a later run the same day.
     *  2. The created transaction gets a deterministic hash derived from the
     *     template id + the due date, so even if the worker runs twice before
     *     the advance commits, the second insert collides on the unique
     *     `transaction_hash` index and no-ops (insert returns -1).
     *
     * A template that missed several cycles (device off) materialises ONCE and
     * its schedule is fast-forwarded past today, rather than back-filling a
     * burst of historical transactions. The cycles beyond the first are
     * counted in [MaterializeResult.skippedCycles] so the skip is visible
     * instead of silent.
     */
    suspend fun materializeDue(today: LocalDate = LocalDate.now()): MaterializeResult {
        val due = dao.getDue(today)
        var created = 0
        var skippedCycles = 0
        for (template in due) {
            try {
                // Counts are added only after the transaction commits, so a
                // rollback cannot inflate them.
                val (createdDelta, skippedDelta) = database.withTransaction {
                    // A concurrent run (periodic vs one-shot catch-up) may have
                    // handled this template first; re-read inside the transaction
                    // so its schedule and skip count are not computed from the
                    // stale copy read before the loop.
                    val fresh = dao.getById(template.id) ?: return@withTransaction 0 to 0
                    if (fresh.nextDueDate.isAfter(today)) return@withTransaction 0 to 0
                    val transaction = fresh.toTransaction()
                    val rowId = accountBalanceRepository.insertTransactionWithBalance(
                        transaction = transaction,
                        bankName = fresh.bankName,
                        accountLast4 = fresh.accountLast4,
                        joinTrip = false
                    )
                    // Advance the schedule regardless of whether the insert was a
                    // fresh row or a dedup no-op (-1): the intent is "this due
                    // date has been handled, move on".
                    dao.updateNextDueDate(fresh.id, nextDueDateAfter(fresh, today))
                    val createdDelta = if (rowId != -1L) 1 else 0
                    val skippedDelta = (fresh.dueOccurrencesThrough(today) - 1).coerceAtLeast(0)
                    createdDelta to skippedDelta
                }
                created += createdDelta
                skippedCycles += skippedDelta
            } catch (e: Exception) {
                // One bad template must not abort the rest of the batch.
                Log.w(TAG, "Failed to materialize recurring template ${template.id}: ${e.message}", e)
            }
        }
        return MaterializeResult(created, skippedCycles)
    }

    /** What a [materializeDue] run did: rows created, and due cycles skipped (device-off catch-up). */
    data class MaterializeResult(val created: Int, val skippedCycles: Int)

    /**
     * The first occurrence strictly after [today], stepping by the template's
     * cadence from its current [RecurringTransactionEntity.nextDueDate]. Loops
     * so a template that missed several cycles lands on the next real future
     * date instead of re-firing immediately.
     */
    private fun nextDueDateAfter(
        template: RecurringTransactionEntity,
        today: LocalDate
    ): LocalDate {
        var next = template.nextDueAfter(template.nextDueDate)
        while (!next.isAfter(today)) {
            next = template.nextDueAfter(next)
        }
        return next
    }

    /**
     * Build the manual transaction for this template, mirroring how
     * `AddTransactionUseCase` constructs a hand-entered one: null SMS fields
     * mark it manual, and a null funding account falls back to "Manual Entry".
     * The date is pinned to the scheduled due date (start of day) so the
     * deterministic hash stays stable across worker re-runs.
     */
    private fun RecurringTransactionEntity.toTransaction(): TransactionEntity {
        val now = LocalDateTime.now()
        return TransactionEntity(
            amount = amount,
            merchantName = merchantName,
            category = category,
            transactionType = transactionType,
            dateTime = nextDueDate.atStartOfDay(),
            description = note,
            smsBody = null,
            bankName = bankName ?: "Manual Entry",
            smsSender = null,
            accountNumber = accountLast4,
            balanceAfter = null,
            transactionHash = recurringTransactionHash(id, amount, merchantName, nextDueDate),
            currency = currency,
            createdAt = now,
            updatedAt = now,
            profileId = profileId,
            isTagReviewed = transactionType !in listOf(
                com.pennywiseai.tracker.data.database.entity.TransactionType.EXPENSE,
                com.pennywiseai.tracker.data.database.entity.TransactionType.CREDIT
            )
        )
    }

    private fun recurringTransactionHash(
        templateId: Long,
        amount: BigDecimal,
        merchant: String,
        dueDate: LocalDate
    ): String {
        // Template id + due date make this deterministic per (template, cycle),
        // so a repeated run before the date advances collides on the unique hash.
        val data = "RECURRING_${templateId}_${amount}_${merchant}_${dueDate}"
        return MessageDigest.getInstance("MD5")
            .digest(data.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
}
