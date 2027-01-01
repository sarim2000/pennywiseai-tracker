package com.pennywiseai.tracker.domain.usecase

import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionState
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.rules.ENTERED_PAIR_PREFIX
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.events.TransactionEvents
import com.pennywiseai.tracker.data.events.TransactionOrigin
import com.pennywiseai.tracker.data.model.TransactionDraft
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.SubscriptionRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.utils.Money
import java.math.BigDecimal
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.UUID
import javax.inject.Inject

class AddTransactionUseCase @Inject constructor(
    private val database: PennyWiseDatabase,
    private val subscriptionRepository: SubscriptionRepository,
    private val accountBalanceRepository: AccountBalanceRepository,
    private val tagRepository: TagRepository,
    private val transactionEvents: TransactionEvents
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
        /** The email sender this was filled in from, so the row stays marked as email's; null for anything else. */
        emailSender: String? = null,
        /** False to stay out of a running trip. */
        joinTrip: Boolean = true,
        /** False when the caller shows the amount itself, where the Chat tab's chip would sit. */
        echoAmount: Boolean = true
    ): Long = insert(
        amount = amount,
        merchant = merchant,
        category = category,
        type = type,
        date = date,
        notes = notes,
        reference = reference,
        tags = tags,
        isRecurring = isRecurring,
        bankName = bankName,
        accountLast4 = accountLast4,
        currency = currency,
        receiptPath = receiptPath,
        budgetCategory = budgetCategory,
        budgetImpactType = budgetImpactType,
        emailSender = emailSender,
        joinTrip = joinTrip
    ).also {
        if (it != -1L) transactionEvents.onSaved(type, TransactionOrigin.MANUAL, money = Money(amount, currency).takeIf { echoAmount })
    }

    /** [execute] without the announcement, for [executeAll], whose caller announces the card once it commits. */
    private suspend fun insert(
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
        emailSender: String? = null,
        joinTrip: Boolean = true
    ): Long {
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
            smsSender = emailSender, // null indicates manual entry
            accountNumber = accountLast4,
            balanceAfter = null,
            transactionHash = transactionHash,
            isRecurring = isRecurring,
            currency = currency,
            createdAt = LocalDateTime.now(),
            updatedAt = LocalDateTime.now(),
            receiptPath = receiptPath,
            budgetCategory = budgetCategory,
            budgetImpactType = budgetImpactType
        )

        // Insert the transaction, its tags, and any recurring subscription as a
        // single atomic unit: if tag-linking (or the subscription insert) fails
        // after the row is written, the whole add rolls back rather than leaving a
        // persisted-but-untagged transaction the user might re-save as a duplicate.
        // Room's withTransaction is reentrant, so insertTransactionWithBalance and
        // setTagsForTransaction (which each open their own) join this outer one.
        return database.withTransaction {
            // For manual/cash accounts the helper pins the opening anchor from the
            // PRE-insert snapshot before inserting, so the recompute includes this
            // new transaction. No-op balance side for SMS / no-account adds.
            val transactionId = accountBalanceRepository.insertTransactionWithBalance(
                transaction = transaction,
                bankName = bankName,
                accountLast4 = accountLast4,
                joinTrip = joinTrip
            )

            // Link tags (create-or-select handled in the repository)
            if (transactionId != -1L && tags.isNotEmpty()) {
                tagRepository.setTagsForTransaction(transactionId, tags)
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
    }

    /**
     * The rows of a chat review card, all or none: a failure rolls every row back, so trying
     * again can't repeat one. A row the database refuses fails the lot rather than vanishing.
     */
    suspend fun executeAll(drafts: List<TransactionDraft>) = database.withTransaction {
        val time = LocalTime.now()
        drafts.forEachIndexed { index, draft ->
            val id = insert(
                amount = draft.amount,
                merchant = draft.merchant,
                category = draft.category,
                type = draft.type,
                // Identical rows need their own hash. The nanos give them one and can't change the day.
                date = draft.date.atTime(time.withNano(index)),
                notes = "Added from chat: \"${draft.sourceText}\"",
                bankName = draft.bankName,
                accountLast4 = draft.accountLast4,
                currency = draft.currency
            )
            check(id != -1L) { "A transaction with the same details already exists" }
        }
    }

    /**
     * Manual account-to-account TRANSFER (#622). Records a single TRANSFER
     * transaction — its `fromAccount`/`toAccount` last4s drive the two-leg
     * balance move in [AccountBalanceRepository.insertTransferWithBalance] — and
     * links any tags. An account in another currency gets [received], the amount
     * that reached it: the transfer is then a linked pair of rows, each moving its own
     * account in its own currency, so no amount crosses currencies. Without it both legs
     * share [currency]. Returns the new row's id, or -1 if an identical transfer exists.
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
        category: String = "Others",
        merchant: String = "Transfer",
        emailSender: String? = null,
        received: Money? = null
    ): Long {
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
            merchantName = merchant,
            category = category,
            transactionType = TransactionType.TRANSFER,
            dateTime = date,
            description = notes,
            reference = reference,
            smsBody = null, // null indicates manual entry
            bankName = fromBankName,
            smsSender = emailSender,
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
        val transactionId = database.withTransaction {
            val transactionId = if (received == null) {
                accountBalanceRepository.insertTransferWithBalance(
                    transaction = transaction,
                    fromBankName = fromBankName,
                    fromLast4 = fromLast4,
                    toBankName = toBankName,
                    toLast4 = toLast4
                )
            } else {
                insertPair(
                    transaction.copy(fromBankName = fromBankName, toBankName = toBankName, transferPairId = ENTERED_PAIR_PREFIX + UUID.randomUUID()),
                    received
                )
            }

            if (transactionId != -1L && tags.isNotEmpty()) {
                tagRepository.setTagsForTransaction(transactionId, tags)
            }
            transactionId
        }
        if (transactionId != -1L) {
            transactionEvents.onSaved(TransactionType.TRANSFER, TransactionOrigin.MANUAL, money = Money(amount, currency))
        }
        return transactionId
    }

    /** Both rows of a transfer between two currencies, or neither. Returns the sending row's id, -1 if it's a duplicate. */
    private suspend fun insertPair(sent: TransactionEntity, received: Money): Long {
        val sentId = accountBalanceRepository.insertTransactionWithBalance(sent, sent.bankName, sent.accountNumber, joinTrip = false)
        if (sentId == -1L) return -1L
        val arrived = sent.copy(
            amount = received.amount,
            currency = received.currency,
            bankName = sent.toBankName,
            accountNumber = sent.toAccount,
            transactionHash = "${sent.transactionHash}_IN"
        )
        // Thrown, so the sending row rolls back with it.
        check(accountBalanceRepository.insertTransactionWithBalance(arrived, arrived.bankName, arrived.accountNumber, joinTrip = false) != -1L) {
            "The receiving half of the transfer already exists"
        }
        return sentId
    }

    private fun generateManualTransactionHash(
        amount: BigDecimal,
        merchant: String,
        date: LocalDateTime
    ): String {
        // Create a unique hash for manual transactions
        // Format: MANUAL_<amount>_<merchant>_<datetime>
        val data = "MANUAL_${amount}_${merchant}_$date"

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
        val data = "TRANSFER_${amount}_${fromBankName}_${fromLast4}_${toBankName}_${toLast4}_$date"

        return MessageDigest.getInstance("MD5")
            .digest(data.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
}
