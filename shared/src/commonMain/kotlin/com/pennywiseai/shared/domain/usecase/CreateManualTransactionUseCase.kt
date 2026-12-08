package com.pennywiseai.shared.domain.usecase

import com.pennywiseai.shared.data.local.dao.AccountCurrencyMismatchException
import com.pennywiseai.shared.data.local.dao.DuplicateSmsTransactionException
import com.pennywiseai.shared.data.local.dao.UnrecognizedSmsGoneException
import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.repository.SharedTransactionRepository
import com.pennywiseai.shared.data.util.currentTimeMillis
import com.pennywiseai.shared.domain.rules.RuleCalendarTime
import kotlinx.datetime.TimeZone

class CreateManualTransactionUseCase(
    private val transactionRepository: SharedTransactionRepository
) {
    /**
     * [resolvesUnrecognizedSmsId]: the waiting bank text this row is added from, removed in the same
     * write. [smsBody] is that text: the row keeps only its fingerprint (the AI importer's hash), so
     * the same text arriving again is a duplicate rather than a second spend.
     */
    suspend fun execute(
        input: ManualTransactionInput,
        resolvesUnrecognizedSmsId: Long? = null,
        smsBody: String? = null
    ): TransactionMutationResult {
        input.validationError()?.let { return TransactionMutationResult.ValidationError(it) }
        val smsHash = smsBody?.let(AiSmsValidator::aiTransactionHash)
        // Saved since it was held (another copy the AI read): adding it would count it twice.
        if (smsHash != null && transactionRepository.getByHash(smsHash) != null) {
            return TransactionMutationResult.ValidationError("This message is already saved. Dismiss it instead.")
        }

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
                    transactionHash = smsHash,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                    ruleLocalTimestamp = RuleCalendarTime.fromEpoch(
                        occurredAt, TimeZone.currentSystemDefault(), hasClock = input.occurredAtEpochMillis != null
                    )?.encode()
                ),
                opensAccount = true,
                resolvesUnrecognizedSmsId = resolvesUnrecognizedSmsId
            )
        } catch (e: AccountCurrencyMismatchException) {
            return e.toValidationError()
        } catch (_: DuplicateSmsTransactionException) {
            return TransactionMutationResult.ValidationError("This message is already saved. Dismiss it instead.")
        } catch (e: UnrecognizedSmsGoneException) {
            return TransactionMutationResult.NotFound(e.message.orEmpty())
        }

        return TransactionMutationResult.Success(id)
    }
}
