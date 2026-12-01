package com.pennywiseai.shared.domain.usecase

import com.pennywiseai.shared.data.local.dao.InvalidTransferException
import com.pennywiseai.shared.data.local.dao.TransactionGoneException
import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.model.SharedTransactionType
import com.pennywiseai.shared.data.repository.SharedTransactionRepository
import com.pennywiseai.shared.data.util.currentTimeMillis
import com.pennywiseai.shared.domain.money.SplitParentChangeException

/** One of the user's accounts, as a transfer names it ("" when it has no last four). */
data class TransferAccount(val bankName: String, val accountLast4: String) {
    val label: String get() = if (accountLast4.isEmpty()) bankName else "$bankName ••$accountLast4"

    internal fun trimmed() = TransferAccount(bankName.trim(), accountLast4.trim())
}

/** Money moved from one of the user's accounts to another, in the currency both are in. */
data class TransferInput(
    val amountMinor: Long,
    val currency: String,
    val occurredAtEpochMillis: Long,
    val note: String?,
    val from: TransferAccount,
    val to: TransferAccount
)

/**
 * A transfer between the user's own accounts is saved as two TRANSFER rows sharing a pair id
 * (Android's linked pair): the leg money leaves, on the source account, and the leg it arrives
 * on, on the destination. Each leg moves only its own account, so the money moves once. Neither
 * is spending or income ([com.pennywiseai.shared.domain.money.PeriodSpending]).
 */
object Transfers {
    /** The category both legs carry. Transfers are never in a spending or income figure, so no budget counts it. */
    const val CATEGORY = "Transfer"

    /** Why [input] can't be saved, or null. The accounts themselves are checked in the write. */
    fun problem(input: TransferInput): String? {
        val from = input.from.trimmed()
        val to = input.to.trimmed()
        return when {
            input.amountMinor <= 0 -> "Amount must be greater than zero"
            input.currency.trim().length != 3 -> "Currency must be a 3-letter code"
            from.bankName.isEmpty() || to.bankName.isEmpty() -> "Pick the account the money leaves and the one it goes to"
            from == to -> "Pick two different accounts"
            else -> null
        }
    }

    /** The two legs of [input] under [pairId]: (leaves [TransferInput.from], arrives on [TransferInput.to]). */
    fun legs(pairId: String, input: TransferInput, now: Long): Pair<SharedTransaction, SharedTransaction> {
        val from = input.from.trimmed()
        val to = input.to.trimmed()
        val note = input.note?.trim()?.takeIf { it.isNotEmpty() }
        fun leg(merchant: String, account: TransferAccount, isIn: Boolean) = SharedTransaction(
            amountMinor = input.amountMinor,
            merchantName = merchant,
            category = CATEGORY,
            transactionType = SharedTransactionType.TRANSFER,
            occurredAtEpochMillis = input.occurredAtEpochMillis,
            note = note,
            currency = input.currency.trim().uppercase(),
            bankName = account.bankName,
            accountLast4 = account.accountLast4.takeIf { it.isNotEmpty() },
            createdAtEpochMillis = now,
            updatedAtEpochMillis = now,
            transferPairId = pairId,
            isTransferIn = isIn
        )
        return leg("Transfer to ${to.label}", from, isIn = false) to leg("Transfer from ${from.label}", to, isIn = true)
    }
}

/** Adds and edits a transfer as its two legs, both written in one database transaction. */
class TransferUseCase(private val transactionRepository: SharedTransactionRepository) {

    /**
     * Saves [input] as a new pair under [pairId], which the caller makes once per form: a
     * repeated save with the same id (a double tap, a retry) finds the pair already there and
     * adds nothing.
     */
    suspend fun add(pairId: String, input: TransferInput): TransactionMutationResult {
        Transfers.problem(input)?.let { return TransactionMutationResult.ValidationError(it) }
        val (from, to) = Transfers.legs(pairId, input, currentTimeMillis())
        return try {
            transactionRepository.insertTransfer(from, to)
            TransactionMutationResult.Success(0L)
        } catch (e: InvalidTransferException) {
            TransactionMutationResult.ValidationError(e.message.orEmpty())
        }
    }

    /** Rewrites both legs of the transfer [transactionId] is one side of. */
    suspend fun update(transactionId: Long, input: TransferInput): TransactionMutationResult {
        Transfers.problem(input)?.let { return TransactionMutationResult.ValidationError(it) }
        val pairId = transactionRepository.getById(transactionId)?.takeUnless { it.isDeleted }?.transferPairId
            ?: return TransactionMutationResult.NotFound("This transfer was deleted")
        val (from, to) = Transfers.legs(pairId, input, currentTimeMillis())
        return try {
            transactionRepository.updateTransfer(from, to)
            TransactionMutationResult.Success(transactionId)
        } catch (e: InvalidTransferException) {
            TransactionMutationResult.ValidationError(e.message.orEmpty())
        } catch (e: TransactionGoneException) {
            TransactionMutationResult.NotFound(e.message.orEmpty())
        } catch (e: SplitParentChangeException) {
            TransactionMutationResult.ValidationError(e.message.orEmpty())
        }
    }
}
