package com.pennywiseai.shared.domain.usecase

import com.pennywiseai.shared.data.local.dao.AccountCurrencyMismatchException
import com.pennywiseai.shared.data.local.dao.UnrecognizedSmsGoneException
import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.repository.SharedTransactionRepository
import com.pennywiseai.shared.data.util.currentTimeMillis

class CreateManualTransactionUseCase(
    private val transactionRepository: SharedTransactionRepository
) {
    /** [resolvesUnrecognizedSmsId]: the waiting bank text this row is added from, removed in the same write. */
    suspend fun execute(input: ManualTransactionInput, resolvesUnrecognizedSmsId: Long? = null): TransactionMutationResult {
        input.validationError()?.let { return TransactionMutationResult.ValidationError(it) }

        val now = currentTimeMillis()
        val occurredAt = input.occurredAtEpochMillis ?: now
        val bankName = input.bankName?.trim()?.takeIf { it.isNotEmpty() }
        val accountLast4 = input.accountLast4?.trim()?.takeIf { it.isNotEmpty() }
        val currency = input.currency.trim().uppercase()

        val id = try {
            transactionRepository.insert(
                SharedTransaction(
                    amountMinor = input.amountMinor,
                    merchantName = input.merchantName.trim(),
                    category = input.category.trim(),
                    transactionType = input.transactionType,
                    occurredAtEpochMillis = occurredAt,
                    note = input.note?.trim()?.takeIf { it.isNotEmpty() },
                    currency = currency,
                    bankName = bankName,
                    accountLast4 = accountLast4,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now
                ),
                opensAccount = true,
                resolvesUnrecognizedSmsId = resolvesUnrecognizedSmsId
            )
        } catch (e: AccountCurrencyMismatchException) {
            return e.toValidationError()
        } catch (e: UnrecognizedSmsGoneException) {
            return TransactionMutationResult.NotFound(e.message.orEmpty())
        }

        return TransactionMutationResult.Success(id)
    }
}
