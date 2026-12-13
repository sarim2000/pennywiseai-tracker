package com.pennywiseai.tracker.domain.usecase

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionState
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.FreezePeriodRepository
import com.pennywiseai.tracker.data.repository.SubscriptionRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import java.math.BigDecimal
import java.security.MessageDigest
import java.time.LocalDateTime
import javax.inject.Inject

class AddTransactionUseCase @Inject constructor(
    private val database: PennyWiseDatabase,
    private val subscriptionRepository: SubscriptionRepository,
    private val accountBalanceRepository: AccountBalanceRepository,
    private val tagRepository: TagRepository,
    private val categoryRepository: com.pennywiseai.tracker.data.repository.CategoryRepository,
    private val financialBrainRealtimeEvaluator: com.pennywiseai.tracker.worker.FinancialBrainRealtimeEvaluator,
    private val budgetThresholdAlertEvaluator: com.pennywiseai.tracker.worker.BudgetThresholdAlertEvaluator? = null,
    private val freezePeriodRepository: FreezePeriodRepository? = null
) {
    suspend fun execute(
        amount: BigDecimal,
        merchant: String,
        category: String,
        type: TransactionType,
        date: LocalDateTime,
        notes: String? = null,
        reference: String? = null,
        tags: List<String> = emptyList(),
        isRecurring: Boolean = false,
        bankName: String? = null,
        accountLast4: String? = null,
        currency: String = "INR",
        receiptPath: String? = null,
        budgetCategory: String? = null,
        budgetImpactType: BudgetImpactType? = null,
        excludedFromAnalytics: Boolean = false,
        bypassDemo: Boolean = false,
        isTagReviewed: Boolean = true
    ): Long {
        check(freezePeriodRepository?.isTimestampFrozen(date, bypassDemo = bypassDemo) != true) {
            "Transactions within an active Freeze Period cannot be added."
        }
        // Generate a unique hash for manual transactions
        val transactionHash = generateManualTransactionHash(
            amount = amount,
            merchant = merchant,
            date = date
        )
        
        // Create the transaction entity
        val transaction = TransactionEntity(
            amount = amount,
            merchantName = merchant,
            category = category,
            transactionType = type,
            dateTime = date,
            description = notes,
            reference = reference,
            smsBody = null, // null indicates manual entry
            bankName = bankName ?: "Manual Entry",
            smsSender = null, // null indicates manual entry
            accountNumber = accountLast4,
            balanceAfter = null,
            transactionHash = transactionHash,
            isRecurring = isRecurring,
            currency = currency,
            createdAt = LocalDateTime.now(),
            updatedAt = LocalDateTime.now(),
            receiptPath = receiptPath,
            budgetCategory = budgetCategory,
            budgetImpactType = budgetImpactType,
            excludedFromAnalytics = excludedFromAnalytics,
            isTagReviewed = if (type in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)) isTagReviewed else true
        )

        // Insert the transaction, its tags, and any recurring subscription as a
        // single atomic unit: if tag-linking (or the subscription insert) fails
        // after the row is written, the whole add rolls back rather than leaving a
        // persisted-but-untagged transaction the user might re-save as a duplicate.
        // Room's withTransaction is reentrant, so insertTransactionWithBalance and
        // setTagsForTransaction (which each open their own) join this outer one.
        val effectiveTags = if (type in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)) {
            val hasNeeds = tags.any { it.equals("NEEDS", ignoreCase = true) }
            val hasWants = tags.any { it.equals("WANTS", ignoreCase = true) }
            if (hasNeeds && hasWants) {
                tags.filterNot { it.equals("WANTS", ignoreCase = true) }
            } else if (!hasNeeds && !hasWants) {
                val cat = categoryRepository.getCategoryByName(category)
                val defTag = cat?.defaultTag ?: "WANTS"
                tags + defTag
            } else {
                tags
            }
        } else {
            tags
        }

        val savedId = database.withTransaction {
            // For manual/cash accounts the helper pins the opening anchor from the
            // PRE-insert snapshot before inserting, so the recompute includes this
            // new transaction. No-op balance side for SMS / no-account adds.
            val transactionId = accountBalanceRepository.insertTransactionWithBalance(
                transaction = transaction,
                bankName = bankName,
                accountLast4 = accountLast4
            )

            // Link tags (create-or-select handled in the repository)
            if (transactionId != -1L && effectiveTags.isNotEmpty()) {
                tagRepository.setTagsForTransaction(transactionId, effectiveTags, bypassDemo = bypassDemo)
            }

            // If marked as recurring, create a subscription
            if (isRecurring && transactionId != -1L) {
                val nextPaymentDate = date.toLocalDate().plusMonths(1) // Default to monthly

                val subscription = SubscriptionEntity(
                    merchantName = merchant,
                    amount = amount,
                    nextPaymentDate = nextPaymentDate,
                    state = SubscriptionState.ACTIVE,
                    // Carry the funding account onto the auto-created subscription so
                    // marking it paid later moves that account's balance — otherwise
                    // this whole class of subscriptions silently skips the #570 fix.
                    bankName = bankName ?: "Manual Entry",
                    accountLast4 = accountLast4,
                    category = category,
                    currency = currency,
                    createdAt = LocalDateTime.now(),
                    updatedAt = LocalDateTime.now()
                )

                subscriptionRepository.insertSubscription(subscription)
            }
            transactionId
        }
        if (savedId != -1L && !bypassDemo) {
            runCatching { financialBrainRealtimeEvaluator.evaluateAndNotifyIfNeeded() }
            runCatching { budgetThresholdAlertEvaluator?.evaluateAndNotify() }
        }
        return savedId
    }
    
    /**
     * Manual account-to-account TRANSFER (#622). Records a single TRANSFER
     * transaction — its `fromAccount`/`toAccount` last4s drive the two-leg
     * balance move in [AccountBalanceRepository.insertTransferWithBalance] — and
     * links any tags. Cross-currency transfers are rejected upstream in the
     * ViewModel (we never sum across currencies); this path assumes both legs
     * share [currency].
     */
    suspend fun executeTransfer(
        amount: BigDecimal,
        date: LocalDateTime,
        notes: String? = null,
        reference: String? = null,
        tags: List<String> = emptyList(),
        currency: String = "INR",
        fromBankName: String,
        fromLast4: String,
        toBankName: String,
        toLast4: String,
        bypassDemo: Boolean = false
    ): Long {
        check(freezePeriodRepository?.isTimestampFrozen(date, bypassDemo = bypassDemo) != true) {
            "Transactions within an active Freeze Period cannot be added."
        }
        // Unique hash incorporating both legs — with bank names, not just last4 —
        // so two distinct transfers (e.g. Kotak ••9999 vs HDFC ••9999 to the same
        // destination for the same amount at the same second) never collide on the
        // unique hash index and silently no-op the second one.
        val transactionHash = generateTransferHash(
            amount = amount,
            fromBankName = fromBankName,
            fromLast4 = fromLast4,
            toBankName = toBankName,
            toLast4 = toLast4,
            date = date
        )

        val transaction = TransactionEntity(
            amount = amount,
            merchantName = "Transfer",
            category = "Others",
            transactionType = TransactionType.TRANSFER,
            dateTime = date,
            description = notes,
            reference = reference,
            smsBody = null, // null indicates manual entry
            bankName = fromBankName,
            smsSender = null,
            accountNumber = fromLast4,
            balanceAfter = null,
            transactionHash = transactionHash,
            currency = currency,
            fromAccount = fromLast4,
            toAccount = toLast4,
            createdAt = LocalDateTime.now(),
            updatedAt = LocalDateTime.now()
        )

        // Insert + both-leg balance move + tag-linking as one atomic unit.
        // Room's withTransaction is reentrant, so the repository's own
        // withTransaction and setTagsForTransaction join this outer one.
        return database.withTransaction {
            val transactionId = accountBalanceRepository.insertTransferWithBalance(
                transaction = transaction,
                fromBankName = fromBankName,
                fromLast4 = fromLast4,
                toBankName = toBankName,
                toLast4 = toLast4
            )

            if (transactionId != -1L && tags.isNotEmpty()) {
                tagRepository.setTagsForTransaction(transactionId, tags, bypassDemo = bypassDemo)
            }
            transactionId
        }
    }

    private fun generateManualTransactionHash(
        amount: BigDecimal,
        merchant: String,
        date: LocalDateTime
    ): String {
        // Create a unique hash for manual transactions
        // Format: MANUAL_<amount>_<merchant>_<datetime>
        val data = "MANUAL_${amount}_${merchant}_${date}"

        return MessageDigest.getInstance("MD5")
            .digest(data.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    private fun generateTransferHash(
        amount: BigDecimal,
        fromBankName: String,
        fromLast4: String,
        toBankName: String,
        toLast4: String,
        date: LocalDateTime
    ): String {
        // Format: TRANSFER_<amount>_<fromBank>_<from>_<toBank>_<to>_<datetime>
        val data = "TRANSFER_${amount}_${fromBankName}_${fromLast4}_${toBankName}_${toLast4}_${date}"

        return MessageDigest.getInstance("MD5")
            .digest(data.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
}