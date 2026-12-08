package com.pennywiseai.shared.domain.usecase

import androidx.room3.withReadTransaction
import androidx.room3.withWriteTransaction
import com.pennywiseai.shared.data.SharedDataGraph
import com.pennywiseai.shared.data.SharedLedgerScope
import com.pennywiseai.shared.data.local.SharedDatabase
import com.pennywiseai.shared.data.local.dao.SharedBillShareItem
import com.pennywiseai.shared.data.local.entity.SharedBillShareEntity
import com.pennywiseai.shared.data.local.entity.SharedLoanEntity
import com.pennywiseai.shared.data.util.currentTimeMillis
import com.pennywiseai.shared.domain.loans.Loans
import com.pennywiseai.shared.domain.money.BillShareRules
import com.pennywiseai.shared.domain.money.LinkedMovements
import kotlinx.coroutines.CancellationException

/** The remaining share on one expense. Its currency is the source transaction's currency. */
data class BillShareAvailability(val availableMinor: Long, val currency: String, val problem: String? = null)

/** Uses the same profile as the host screen throughout each read or write. */
class BillSharing internal constructor(private val scope: SharedLedgerScope) {
    private val graph: SharedDataGraph get() = scope.graph()

    companion object {
        fun forProfile(profileId: String): BillSharing = BillSharing(SharedDataGraph.scope(profileId))
    }

    @Throws(Exception::class)
    suspend fun sharesForTransaction(transactionId: Long): List<SharedBillShareItem> =
        graph.database.billShareDao().forTransaction(transactionId)

    @Throws(Exception::class)
    suspend fun sharesForLoan(loanId: Long): List<SharedBillShareItem> =
        graph.database.billShareDao().forLoan(loanId)

    @Throws(Exception::class)
    suspend fun availability(transactionId: Long): BillShareAvailability? {
        val database = graph.database
        return database.withReadTransaction {
            val ledger = database.ledgerDao()
            val row = ledger.byId(transactionId)?.takeUnless { it.isDeleted } ?: return@withReadTransaction null
            val available = LinkedMovements.availableMinor(row.amountMinor, ledger.movementAmounts(row.id))
            val problem = when {
                row.occurredAtEpochMillis > currentTimeMillis() -> "Choose an expense that already happened."
                else -> BillShareRules.sourceProblem(row.transactionType, ledger.splitCount(row.id) > 0, row.amountMinor)
                    ?: "Every part of this bill is already allocated.".takeIf { available == 0L }
            }
            BillShareAvailability(available, row.currency, problem)
        }
    }

    /**
     * One immutable share. Its principal increase and relation to the bill commit
     * together. [uid] is minted once by the form and identifies a replay.
     */
    @Throws(CancellationException::class)
    suspend fun allocate(
        uid: String,
        transactionId: Long,
        amountMinor: Long,
        existingLoanId: Long?,
        newPersonName: String?
    ): String? = save { db ->
        val shares = db.billShareDao()
        if (shares.hasUid(uid)) return@save
        require(uid.isNotBlank()) { "This share needs an identity." }
        val ledger = db.ledgerDao()
        val source = requireNotNull(ledger.byId(transactionId)?.takeUnless { it.isDeleted }) { "This transaction was deleted." }
        require(source.occurredAtEpochMillis <= currentTimeMillis()) { "Choose an expense that already happened." }
        BillShareRules.sourceProblem(source.transactionType, ledger.splitCount(source.id) > 0, source.amountMinor)?.let {
            throw IllegalArgumentException(it)
        }
        val loans = db.loanDao()
        val existing = existingLoanId?.let { id -> requireNotNull(loans.loan(id)) { "This loan was deleted." } }
        if (existing != null) {
            require(!existing.isArchived && existing.direction == Loans.LENT && existing.currency == source.currency) {
                "Choose an open loan in ${source.currency} for money owed to you."
            }
        }
        val person = existing?.personName ?: newPersonName.orEmpty().trim()
        val invalid = Loans.loanProblem(person, Loans.LENT, amountMinor, source.currency)
        if (invalid != null) throw IllegalArgumentException(invalid)
        val used = LinkedMovements.availableMinor(source.amountMinor, ledger.movementAmounts(source.id))
        val recipients = shares.forTransaction(source.id)
        BillShareRules.shareProblem(
            amountMinor,
            used,
            recipients.any { it.personName.equals(person, ignoreCase = true) },
            recipients.size
        )?.let { throw IllegalArgumentException(it) }

        val now = currentTimeMillis()
        val loanId = if (existing == null) {
            loans.create(
                SharedLoanEntity(
                    uid = "bill:$uid", personName = person, direction = Loans.LENT, amountMinor = amountMinor,
                    currency = source.currency, occurredAtEpochMillis = source.occurredAtEpochMillis,
                    createdAtEpochMillis = now, updatedAtEpochMillis = now
                )
            )
        } else {
            val principal = requireNotNull(BillShareRules.newPrincipal(existing.amountMinor, amountMinor)) { "The loan amount is too large." }
            loans.updatePrincipal(existing.id, principal, now)
            existing.id
        }
        shares.insert(
            SharedBillShareEntity(
                uid, source.id, loanId, amountMinor, source.currency, source.occurredAtEpochMillis
            )
        )
    }

    @Throws(CancellationException::class)
    suspend fun archiveLoan(loanId: Long, archived: Boolean): String? = save { db ->
        require(db.loanDao().setArchived(loanId, archived, currentTimeMillis()) > 0) { "This loan was deleted." }
    }

    private suspend fun save(block: suspend (SharedDatabase) -> Unit): String? = try {
        val database = graph.database
        database.withWriteTransaction { block(database) }
        null
    } catch (exception: CancellationException) {
        throw exception
    } catch (exception: IllegalArgumentException) {
        exception.message ?: "Couldn’t save the bill share."
    } catch (_: Exception) {
        "Couldn’t save the bill share. Try again."
    }
}
