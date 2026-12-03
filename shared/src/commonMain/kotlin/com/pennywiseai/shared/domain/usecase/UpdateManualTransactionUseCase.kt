package com.pennywiseai.shared.domain.usecase

import com.pennywiseai.shared.data.local.dao.AccountCurrencyMismatchException
import com.pennywiseai.shared.data.local.dao.TransactionGoneException
import com.pennywiseai.shared.data.local.dao.TransferPairChangeException
import com.pennywiseai.shared.data.model.SharedTransactionType
import com.pennywiseai.shared.data.repository.SharedTransactionRepository
import com.pennywiseai.shared.data.util.currentTimeMillis
import com.pennywiseai.shared.domain.cards.CardStatementPaymentChangeException
import com.pennywiseai.shared.domain.money.LinkedSourceChangeException
import com.pennywiseai.shared.domain.money.SplitParentChangeException
import com.pennywiseai.shared.domain.rules.RuleCalendarTime
import kotlinx.datetime.TimeZone

class UpdateManualTransactionUseCase(
    private val transactionRepository: SharedTransactionRepository
) {
    suspend fun execute(transactionId: Long, input: ManualTransactionInput): TransactionMutationResult {
        input.validationError()?.let { return TransactionMutationResult.ValidationError(it) }

        // A deleted row stays as a marker: saving over it would bring it back into the balance.
        val existing = transactionRepository.getById(transactionId)?.takeUnless { it.isDeleted }
            ?: return TransactionMutationResult.NotFound("Transaction not found")

        val bankName = input.bankName?.trim()?.takeIf { it.isNotEmpty() }
        val accountLast4 = input.accountLast4?.trim()?.takeIf { it.isNotEmpty() }
        val currency = input.currency.trim().uppercase()
        val changedTime = input.occurredAtEpochMillis?.takeUnless { it == existing.occurredAtEpochMillis }

        try {
            transactionRepository.update(
                existing.copy(
                    amountMinor = input.amountMinor,
                    merchantName = input.merchantName.trim(),
                    category = input.category.trim(),
                    transactionType = input.transactionType,
                    occurredAtEpochMillis = input.occurredAtEpochMillis ?: existing.occurredAtEpochMillis,
                    note = input.note?.trim()?.takeIf { it.isNotEmpty() },
                    currency = currency,
                    bankName = bankName,
                    accountLast4 = accountLast4,
                    // Only INCOME can be a refund: a row edited into another type stops being one.
                    isRefund = existing.isRefund && input.transactionType == SharedTransactionType.INCOME,
                    updatedAtEpochMillis = currentTimeMillis(),
                    ruleLocalTimestamp = if (changedTime == null) existing.ruleLocalTimestamp else
                        RuleCalendarTime.fromEpoch(changedTime, TimeZone.currentSystemDefault(), hasClock = true)?.encode()
                ),
                opensAccount = true
            )
        } catch (e: AccountCurrencyMismatchException) {
            return e.toValidationError()
        } catch (e: SplitParentChangeException) {
            return TransactionMutationResult.ValidationError(e.message ?: "This transaction is split")
        } catch (e: LinkedSourceChangeException) {
            return TransactionMutationResult.ValidationError(e.message.orEmpty())
        } catch (e: CardStatementPaymentChangeException) {
            return TransactionMutationResult.ValidationError(e.message.orEmpty())
        } catch (e: TransferPairChangeException) {
            return TransactionMutationResult.ValidationError(e.message.orEmpty())
        } catch (e: TransactionGoneException) {
            return TransactionMutationResult.NotFound(e.message ?: "This transaction was deleted")
        }

        return TransactionMutationResult.Success(transactionId)
    }
}
