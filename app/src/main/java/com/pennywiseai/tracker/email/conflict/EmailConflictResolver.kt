package com.pennywiseai.tracker.email.conflict

import com.pennywiseai.tracker.data.manager.EmailChannelTag
import com.pennywiseai.tracker.data.manager.SmsTransactionProcessor
import com.pennywiseai.tracker.data.manager.TransactionConflictMerger
import com.pennywiseai.tracker.data.mapper.toEntity
import com.pennywiseai.tracker.data.preferences.BankAccountMergeStore
import com.pennywiseai.tracker.data.repository.TransactionRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Resolves held SMS <-> Email conflict pairs when the user chooses either
 * "Duplicate" (SMS-first merge + email field enrichment) or "Different" (save both separately).
 */
@Singleton
class EmailConflictResolver @Inject constructor(
    private val conflictStore: EmailConflictStore,
    private val transactionRepository: TransactionRepository,
    private val smsTransactionProcessor: SmsTransactionProcessor,
    private val conflictNotifier: EmailConflictNotifier
) {
    val pendingConflicts: Flow<List<PendingTransactionConflict>> = conflictStore.pendingConflicts

    /**
     * Cancels any leftover pending-conflict notification immediately when the user opens the app
     * and auto-processes any legacy held entries from earlier builds through the zero-prompt
     * smart deduplicator so no held transactions are lost.
     */
    suspend fun clearNotificationsAndDrainLegacyConflicts() {
        conflictNotifier.cancel()
        val legacy = conflictStore.getAll()
        if (legacy.isEmpty()) return
        for (conflict in legacy) {
            runCatching {
                val parsed = conflict.incomingPayload.toParsedTransaction()
                smsTransactionProcessor.saveParsedTransaction(
                    parsedInput = parsed,
                    smsBody = parsed.smsBody,
                    dateOnlyPrecision = false,
                    bypassConflictCheck = false
                )
            }
            conflictStore.removeConflict(conflict.id)
        }
        conflictNotifier.cancel()
    }

    suspend fun resolveAsDifferent(conflictId: String) {
        val conflict = conflictStore.getById(conflictId) ?: return
        val parsed = conflict.incomingPayload.toParsedTransaction()
        smsTransactionProcessor.saveParsedTransaction(
            parsedInput = parsed,
            smsBody = parsed.smsBody,
            dateOnlyPrecision = false,
            bypassConflictCheck = true
        )
        conflictStore.removeConflict(conflictId)
        conflictNotifier.cancel()
    }

    suspend fun resolveAsDuplicate(conflictId: String) {
        val conflict = conflictStore.getById(conflictId) ?: return
        val parsed = conflict.incomingPayload.toParsedTransaction().let { candidate ->
            val uniqueHash = candidate.transactionHash?.takeIf { it.isNotBlank() }
                ?: "${candidate.generateTransactionId()}_t${candidate.timestamp}"
            candidate.copy(transactionHash = uniqueHash)
        }

        val existing = transactionRepository.getTransactionById(
            conflict.existingTransactionId,
            bypassDemo = true
        )
        if (existing != null && !existing.isDeleted) {
            val winnerId = existing.duplicateOfId ?: existing.id
            val existingIsEmail = EmailChannelTag.isEmailSender(existing.smsSender)
            val incomingIsEmail = EmailChannelTag.isEmailSender(parsed.sender)
            if (existingIsEmail && !incomingIsEmail) {
                smsTransactionProcessor.saveParsedTransactionPromotedOverEmail(
                    parsedInput = parsed,
                    smsBody = parsed.smsBody,
                    replacedEmailWinnerId = winnerId
                )
            } else {
                smsTransactionProcessor.saveParsedTransactionAsLinkedDuplicate(
                    parsedInput = parsed,
                    smsBody = parsed.smsBody,
                    duplicateOfWinnerId = winnerId
                )
            }
        }

        conflictStore.removeConflict(conflictId)
        conflictNotifier.cancel()
    }
}
