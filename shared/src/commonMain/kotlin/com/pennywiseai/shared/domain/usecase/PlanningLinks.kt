@file:OptIn(kotlin.time.ExperimentalTime::class)

package com.pennywiseai.shared.domain.usecase

import androidx.room3.withWriteTransaction
import com.pennywiseai.shared.SharedRecentTransactionItem
import com.pennywiseai.shared.data.SharedDataGraph
import com.pennywiseai.shared.data.SharedLedgerScope
import com.pennywiseai.shared.data.local.SharedDatabase
import com.pennywiseai.shared.data.local.entity.SharedGoalContributionEntity
import com.pennywiseai.shared.data.local.entity.SharedLoanPaymentEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import com.pennywiseai.shared.data.util.currentTimeMillis
import com.pennywiseai.shared.domain.money.LinkedMovementKind
import com.pennywiseai.shared.domain.money.LinkedMovements
import com.pennywiseai.shared.domain.money.toItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

data class PlanningLinkCandidate(val transaction: SharedRecentTransactionItem, val availableMinor: Long)

/** A link uses an existing source only. It never writes a new ledger transaction or moves a balance. */
class PlanningLinks internal constructor(private val scope: SharedLedgerScope) {
    private val graph: SharedDataGraph get() = scope.graph()

    companion object {
        val shared: PlanningLinks get() = forProfile(SharedDataGraph.activeProfileId())

        fun forProfile(profileId: String): PlanningLinks = PlanningLinks(SharedDataGraph.scope(profileId))
    }

    @Throws(Exception::class)
    suspend fun goalCandidates(goalId: Long): List<PlanningLinkCandidate> {
        val goal = graph.database.goalDao().goal(goalId) ?: return emptyList()
        return candidates(LinkedMovementKind.GOAL, goal.currency)
    }

    @Throws(Exception::class)
    suspend fun loanCandidates(loanId: Long): List<PlanningLinkCandidate> {
        val loans = graph.database.loanDao()
        val loan = loans.loan(loanId) ?: return emptyList()
        return candidates(
            LinkedMovements.loanRepaymentKind(loan.direction), loan.currency,
            firstLoanDay(loan.occurredAtEpochMillis), withoutCategorySplits = loans.isBillOriginLoan(loanId)
        )
    }

    private suspend fun candidates(
        kind: LinkedMovementKind,
        currency: String,
        earliest: Long = Long.MIN_VALUE,
        withoutCategorySplits: Boolean = false
    ): List<PlanningLinkCandidate> {
        val used = graph.database.ledgerDao().movementAllocations().groupBy({ it.transactionId }, { it.amountMinor })
        val now = currentTimeMillis()
        return graph.transactionRepository.observeTransactions().first()
            .filter { it.occurredAtEpochMillis in earliest..now }
            .filter { !withoutCategorySplits || it.splits.isEmpty() }
            .filter { LinkedMovements.eligible(kind, it.transactionType.name, it.isRefund, it.currency, currency) }
            .mapNotNull {
                val amount = LinkedMovements.availableMinor(it.amountMinor, used[it.id].orEmpty())
                if (amount > 0) PlanningLinkCandidate(it.toItem(), amount) else null
            }
    }

    @Throws(CancellationException::class)
    suspend fun addGoalContribution(uid: String, goalId: Long, transactionId: Long, amountMinor: Long, note: String?): String? =
        write { database ->
            val goals = database.goalDao()
            if (goals.contributionByUid(uid) != null) return@write
            val goal = requireNotNull(goals.goal(goalId)) { "This goal was deleted." }
            val source = database.source(LinkedMovementKind.GOAL, goal.currency, transactionId, amountMinor)
            goals.addContribution(
                SharedGoalContributionEntity(
                    uid = uid,
                    goalId = goalId,
                    amountMinor = amountMinor,
                    occurredAtEpochMillis = source.occurredAtEpochMillis,
                    note = note?.trim()?.ifEmpty { null },
                    createdAtEpochMillis = currentTimeMillis(),
                    transactionId = transactionId
                ),
                source.currency
            )
        }

    @Throws(CancellationException::class)
    suspend fun addLoanRepayment(uid: String, loanId: Long, transactionId: Long, amountMinor: Long, note: String?): String? =
        write { database ->
            val loans = database.loanDao()
            if (loans.paymentByUid(uid) != null) return@write
            val loan = requireNotNull(loans.loan(loanId)) { "This loan was deleted." }
            val source = database.source(LinkedMovements.loanRepaymentKind(loan.direction), loan.currency, transactionId, amountMinor)
            if (loans.isBillOriginLoan(loanId)) {
                require(database.ledgerDao().splitCount(source.id) == 0) {
                    "Remove the transaction’s category split before linking this bill repayment."
                }
            }
            require(source.occurredAtEpochMillis >= firstLoanDay(loan.occurredAtEpochMillis)) {
                "Choose a transaction dated on or after the loan."
            }
            loans.addPayment(
                SharedLoanPaymentEntity(
                    uid = uid,
                    loanId = loanId,
                    amountMinor = amountMinor,
                    occurredAtEpochMillis = source.occurredAtEpochMillis,
                    note = note?.trim()?.ifEmpty { null },
                    createdAtEpochMillis = currentTimeMillis(),
                    transactionId = transactionId
                ),
                source.currency
            )
        }

    @Throws(CancellationException::class)
    suspend fun unlinkGoalContribution(id: Long): String? = write { it.goalDao().unlinkContribution(id) }

    @Throws(CancellationException::class)
    suspend fun unlinkLoanRepayment(id: Long): String? = write { it.loanDao().unlinkPayment(id) }

    private suspend fun SharedDatabase.source(
        kind: LinkedMovementKind,
        currency: String,
        transactionId: Long,
        amountMinor: Long
    ): SharedTransactionEntity {
        val ledger = ledgerDao()
        val row = requireNotNull(ledger.byId(transactionId)?.takeUnless { it.isDeleted }) { "This transaction was deleted." }
        require(row.occurredAtEpochMillis <= currentTimeMillis()) { "Choose a transaction that already happened." }
        require(LinkedMovements.eligible(kind, row.transactionType, row.isRefund, row.currency, currency)) {
            "Choose an eligible transaction in ${currency.uppercase()}."
        }
        require(amountMinor > 0 && amountMinor <= LinkedMovements.availableMinor(row.amountMinor, ledger.movementAmounts(row.id))) {
            "Enter an amount within this transaction’s available share."
        }
        return row
    }

    private fun firstLoanDay(atEpochMillis: Long): Long {
        val zone = TimeZone.currentSystemDefault()
        return Instant.fromEpochMilliseconds(atEpochMillis).toLocalDateTime(zone).date.atStartOfDayIn(zone).toEpochMilliseconds()
    }

    private suspend fun write(block: suspend (SharedDatabase) -> Unit): String? = try {
        val database = graph.database
        database.withWriteTransaction { block(database) }
        null
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (invalid: IllegalArgumentException) {
        invalid.message ?: "Couldn’t link this transaction."
    } catch (_: Exception) {
        "Couldn’t save the link. Try again."
    }
}
