package com.pennywiseai.tracker.data.manager

import com.pennywiseai.tracker.data.preferences.BankAccountMergeStore

import android.content.Context
import android.util.Log
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.bank.BankParserFactory
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.CardType
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.mapper.toEntity
import com.pennywiseai.tracker.data.mapper.toEntityType
import com.pennywiseai.tracker.utils.BalanceCalculator
import com.pennywiseai.tracker.utils.LocationFlavorBehavior
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.CardRepository
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.preferences.TrackingOnlyAccountsStore
import com.pennywiseai.tracker.data.repository.MerchantMappingRepository
import com.pennywiseai.tracker.data.repository.mappingFits
import com.pennywiseai.tracker.data.repository.SubscriptionRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.data.repository.TransactionLocationRepository
import com.pennywiseai.tracker.data.repository.cardForSms
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import kotlinx.coroutines.flow.first
import com.pennywiseai.tracker.domain.model.rule.LocationRuleChange
import com.pennywiseai.tracker.domain.model.rule.locationChange
import com.pennywiseai.tracker.domain.model.rule.tagChanges
import com.pennywiseai.tracker.presentation.common.isCategoryNameCompatibleWithType
import com.pennywiseai.tracker.domain.repository.RuleRepository
import com.pennywiseai.tracker.domain.service.RuleEngine
import java.math.BigDecimal
import java.time.Instant
import com.pennywiseai.tracker.receiver.BankNotificationConfig
import kotlinx.coroutines.sync.withLock
import java.time.LocalDateTime
import java.time.ZoneId
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Shared processor for SMS transactions. Used by both SmsBroadcastReceiver
 * and OptimizedSmsReaderWorker to ensure consistent transaction processing.
 */
@Singleton
class SmsTransactionProcessor @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val transactionRepository: TransactionRepository,
    private val accountBalanceRepository: AccountBalanceRepository,
    private val cardRepository: CardRepository,
    private val merchantMappingRepository: MerchantMappingRepository,
    private val subscriptionRepository: SubscriptionRepository,
    private val ruleRepository: RuleRepository,
    private val ruleEngine: RuleEngine,
    private val tagRepository: TagRepository,
    private val ignoredAccountsStore: IgnoredAccountsStore,
    private val trackingOnlyAccountsStore: TrackingOnlyAccountsStore,
    private val database: PennyWiseDatabase,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val transactionLocationRepository: TransactionLocationRepository,
    private val categoryRepository: com.pennywiseai.tracker.data.repository.CategoryRepository,
    private val emailConflictStore: com.pennywiseai.tracker.email.conflict.EmailConflictStore,
    private val emailConflictNotifier: com.pennywiseai.tracker.email.conflict.EmailConflictNotifier,
    private val freezePeriodDao: com.pennywiseai.tracker.data.database.dao.FreezePeriodDao? = null
) {
    private suspend fun isDateFrozen(dateTime: java.time.LocalDateTime): Boolean =
        freezePeriodDao?.isTimestampFrozen(dateTime) == true

    private suspend fun isTxFrozen(tx: TransactionEntity): Boolean =
        tx.isFrozen || isDateFrozen(tx.dateTime)
    private val bankAccountMerges = BankAccountMergeStore(appContext)
    companion object {
        private const val TAG = "SmsTransactionProcessor"
    }

    /**
     * Result of processing an SMS message
     */
    data class ProcessingResult(
        val success: Boolean,
        val transactionId: Long? = null,
        val reason: String? = null,
        /**
         * True when nothing was saved on purpose (the account is ignored), as
         * opposed to a parse or storage failure. Callers that queue a message
         * for retry should treat this as settled, not as something to try again.
         */
        val intentionallySkipped: Boolean = false,
        /** Set when this charge may be a subscription at a new price; nothing changes until the user confirms. */
        val priceChange: PriceChange? = null,
        /** True when a duplicate from the opposite channel (SMS <-> Email) was merged in place. */
        val mergedDuplicate: Boolean = false,
        /** True when saving threw, so nothing was decided about this message and it is worth keeping. */
        val failed: Boolean = false,
        /** True when one of the user's blocking rules stopped it. */
        val blockedByRule: Boolean = false
    )

    /** [subscriptionName] bills [previousAmount]; the saved charge carries the new amount and currency. */
    data class PriceChange(val subscriptionName: String, val previousAmount: BigDecimal)

    /**
     * Parses and saves a transaction from an SMS message.
     *
     * @param sender SMS sender address
     * @param body SMS body text
     * @param timestamp SMS timestamp in milliseconds
     * @return ProcessingResult indicating success/failure and transaction ID
     */
    suspend fun processAndSaveTransaction(
        sender: String,
        body: String,
        timestamp: Long,
        transactionHashOverride: String? = null,
        isLiveSms: Boolean = false
    ): ProcessingResult {
        try {
            // Some senders are shared by multiple parsers (e.g. M-Pesa
            // Kenya/Tanzania/Mozambique all use "M-Pesa"), so try every parser
            // that handles this sender and use the first whose content parses.
            val parsers = BankParserFactory.getParsers(sender)
            if (parsers.isEmpty()) {
                return ProcessingResult(false, reason = "No parser found for sender: $sender")
            }

            // Parse the SMS
            val parsedTransaction = parsers.firstNotNullOfOrNull { it.parse(body, sender, timestamp) }
                ?: return ProcessingResult(false, reason = "Could not parse transaction from SMS")

            val effectiveHash = transactionHashOverride
                ?: if (isLiveSms) {
                    "${parsedTransaction.generateTransactionId()}_t$timestamp"
                } else {
                    parsedTransaction.transactionHash
                }
            val prepared = if (effectiveHash != null) {
                parsedTransaction.copy(transactionHash = effectiveHash)
            } else {
                parsedTransaction
            }

            Log.d(TAG, "Parsed transaction: ${prepared.amount} from ${prepared.bankName}")

            // Save the transaction
            return saveParsedTransactionInternal(
                parsedInput = prepared,
                smsBody = body,
                dateOnlyPrecision = false,
                bypassConflictCheck = false,
                restoreDeleted = false,
                isLiveSms = isLiveSms,
                forcedDuplicateOfId = null,
                supersedeWinnerId = null
            )
        } catch (e: Exception) {
            Log.e(TAG, "Error processing SMS", e)
            return ProcessingResult(false, reason = e.message)
        }
    }

    /**
     * Saves a parsed transaction explicitly linked as a duplicate of [duplicateOfWinnerId]
     * (used when resolving an ambiguous SMS <-> Email conflict as duplicate).
     */
    suspend fun saveParsedTransactionAsLinkedDuplicate(
        parsedInput: ParsedTransaction,
        smsBody: String,
        duplicateOfWinnerId: Long
    ): ProcessingResult = saveParsedTransactionInternal(
        parsedInput = parsedInput,
        smsBody = smsBody,
        dateOnlyPrecision = false,
        bypassConflictCheck = true,
        restoreDeleted = false,
        isLiveSms = false,
        forcedDuplicateOfId = duplicateOfWinnerId,
        supersedeWinnerId = null
    )

    /**
     * Saves an SMS transaction as the primary winner while demoting an existing Email winner
     * ([replacedEmailWinnerId]) to a linked duplicate behind it (SMS takes priority over Email).
     */
    suspend fun saveParsedTransactionPromotedOverEmail(
        parsedInput: ParsedTransaction,
        smsBody: String,
        replacedEmailWinnerId: Long
    ): ProcessingResult = saveParsedTransactionInternal(
        parsedInput = parsedInput,
        smsBody = smsBody,
        dateOnlyPrecision = false,
        bypassConflictCheck = true,
        restoreDeleted = false,
        isLiveSms = false,
        forcedDuplicateOfId = null,
        supersedeWinnerId = replacedEmailWinnerId
    )

    /**
     * Saves a parsed transaction to the database with all necessary processing:
     * - Duplicate detection
     * - Merchant mapping
     * - Rule application
     * - Subscription matching
     * - Balance updates
     */
    suspend fun saveParsedTransaction(
        parsedInput: ParsedTransaction,
        smsBody: String,
        dateOnlyPrecision: Boolean = false,
        bypassConflictCheck: Boolean = false,
        restoreDeleted: Boolean = false,
        sameEventWindow: java.time.Duration? = null
    ): ProcessingResult = saveParsedTransactionInternal(
        parsedInput = parsedInput,
        smsBody = smsBody,
        dateOnlyPrecision = dateOnlyPrecision,
        bypassConflictCheck = bypassConflictCheck,
        restoreDeleted = restoreDeleted,
        isLiveSms = false,
        forcedDuplicateOfId = null,
        supersedeWinnerId = null,
        sameEventWindow = sameEventWindow
    )

    private suspend fun saveParsedTransactionInternal(
        parsedInput: ParsedTransaction,
        smsBody: String,
        dateOnlyPrecision: Boolean,
        bypassConflictCheck: Boolean,
        restoreDeleted: Boolean,
        isLiveSms: Boolean,
        forcedDuplicateOfId: Long?,
        supersedeWinnerId: Long?,
        sameEventWindow: java.time.Duration? = null
    ): ProcessingResult = BankAccountMergeStore.mutationMutex.withLock {
        // One lock across the SMS receiver and the notification listener: a bank
        // that texts and pushes at the same moment would otherwise let both pass
        // the duplicate check before either insert lands.
        try {
            val parsedTransaction = bankAccountMerges.resolve(parsedInput)
            // Convert to entity
            val entity = parsedTransaction.toEntity()

            if (isDateFrozen(entity.dateTime)) {
                return ProcessingResult(
                    success = false,
                    reason = "Transaction timestamp falls inside a freeze period",
                    intentionallySkipped = true
                )
            }

            // An ignored account's messages are dropped before anything is
            // stored, so no row and no notification (#826). A debit-card
            // purchase reports the card's digits while the money leaves the
            // linked account, so check both — ignoring the account has to stop
            // its card spend too.
            val linkedAccountLast4 = if (parsedTransaction.isFromCard) {
                parsedTransaction.accountLast4?.let {
                    cardRepository.getCard(parsedTransaction.bankName, it)?.accountLast4
                }
            } else null
            if (ignoredAccountsStore.isIgnored(
                    entity.bankName,
                    entity.accountNumber,
                    linkedAccountLast4
                )
            ) {
                return ProcessingResult(
                    success = false,
                    reason = "Account is ignored",
                    intentionallySkipped = true
                )
            }

            // Check if this transaction was previously deleted by the user
            val existingTransaction = transactionRepository.getTransactionByHash(entity.transactionHash)
            if (existingTransaction != null) {
                if (isTxFrozen(existingTransaction)) {
                    return ProcessingResult(
                        success = false,
                        reason = "Existing transaction is frozen",
                        intentionallySkipped = true
                    )
                }
                if (existingTransaction.isDeleted) {
                    if (restoreDeleted) {
                        transactionRepository.deleteTransaction(existingTransaction, hardDelete = true, bypassDemo = true)
                    } else {
                        Log.d(TAG, "Skipping previously deleted transaction with hash: ${entity.transactionHash}")
                        return ProcessingResult(false, reason = "Transaction was previously deleted")
                    }
                } else {
                    // Transaction already exists and not deleted - normal deduplication
                    Log.d(TAG, "Transaction already exists: ${entity.transactionHash}")
                    return ProcessingResult(false, reason = "Duplicate transaction")
                }
            }

            if (sameEventWindow != null) {
                entity.smsBody?.let { body ->
                    transactionRepository.getAnyBySmsAround(body, entity.smsSender, entity.dateTime, sameEventWindow)?.let { stored ->
                        if (isTxFrozen(stored)) {
                            return ProcessingResult(false, reason = "Existing transaction is frozen", intentionallySkipped = true)
                        }
                        if (stored.isDeleted && !restoreDeleted) {
                            return ProcessingResult(false, reason = "Transaction was previously deleted")
                        }
                        return ProcessingResult(false, reason = "Duplicate transaction")
                    }
                }
            }

            var linkedDuplicateOfId: Long? = forcedDuplicateOfId
            var supersededEmailWinner: TransactionEntity? = supersedeWinnerId?.let { id ->
                transactionRepository.getTransactionById(id, bypassDemo = true)
                    ?.takeIf { !it.isDeleted && it.duplicateOfId == null }
            }

            // Never assume SMS-to-SMS duplicates by body/timeless match (#live identical SMS support).
            // Same-channel notification vs SMS or Email vs SMS duplicates are saved as linked rows
            // attached to the winning transaction (`duplicate_of_id`).
            if (linkedDuplicateOfId == null && supersededEmailWinner == null && entity.bankName in BankNotificationConfig.notificationBankNames) {
                val nearby = transactionRepository.getTransactionByAmountAndDateIncludingDeleted(
                    entity.amount,
                    entity.dateTime.minusMinutes(2),
                    entity.dateTime.plusMinutes(2)
                ).filter { it.duplicateOfId == null }
                val otherChannelMatch = nearby.firstOrNull { candidate ->
                    TransactionDeduplication.isBookedByOtherChannel(
                        entity, listOf(candidate), BankNotificationConfig.notificationAliases
                    )
                }
                if (otherChannelMatch != null) {
                    if (isTxFrozen(otherChannelMatch)) {
                        return ProcessingResult(
                            success = false,
                            reason = "Matched transaction is frozen",
                            intentionallySkipped = true
                        )
                    }
                    if (otherChannelMatch.isDeleted) {
                        if (!restoreDeleted) {
                            Log.d(TAG, "Skipping deleted notification-booked charge: ${entity.transactionHash}")
                            return ProcessingResult(false, reason = "Transaction was previously deleted")
                        }
                    } else {
                        linkedDuplicateOfId = otherChannelMatch.duplicateOfId ?: otherChannelMatch.id
                    }
                }
            }

            // Bidirectional SMS <-> Email automatic smart deduplication (zero user prompts).
            if (linkedDuplicateOfId == null && supersededEmailWinner == null && !bypassConflictCheck) {
                val incomingIsEmail = EmailChannelTag.isEmailSender(entity.smsSender)
                val crossChannelCandidates = TransactionDeduplication.selectSortedCrossChannelCandidates(
                    incoming = entity,
                    candidates = transactionRepository.getTransactionByAmountAndDateIncludingDeleted(
                        entity.amount,
                        entity.dateTime.minusHours(48),
                        entity.dateTime.plusHours(48)
                    ).filter { it.duplicateOfId == null }
                )

                val incomingLinked = buildSet {
                    linkedAccountLast4?.let(::add)
                    if (!entity.bankName.isNullOrBlank() && !entity.accountNumber.isNullOrBlank()) {
                        cardRepository.getCard(entity.bankName, entity.accountNumber)?.accountLast4?.let(::add)
                    }
                }

                var confidentExisting: TransactionEntity? = null
                for (candidate in crossChannelCandidates) {
                    // Clean cross-channel safeguard: if this cluster already contains a message
                    // from the incoming channel, do not attach another message from the same channel.
                    if (!candidate.isDeleted && transactionRepository.hasClusterChannelPartner(candidate, incomingIsEmail)) {
                        continue
                    }
                    val existingLinked = if (!candidate.bankName.isNullOrBlank() && !candidate.accountNumber.isNullOrBlank()) {
                        setOfNotNull(cardRepository.getCard(candidate.bankName, candidate.accountNumber)?.accountLast4)
                    } else emptySet()

                    val verdict = TransactionDeduplication.evaluateSmsEmailMatch(
                        existing = candidate,
                        incoming = entity,
                        incomingIsEmail = incomingIsEmail,
                        incomingDateOnlyPrecision = dateOnlyPrecision,
                        existingLinkedAccounts = existingLinked,
                        incomingLinkedAccounts = incomingLinked
                    )
                    if (verdict is TransactionDeduplication.CrossChannelVerdict.ConfidentDuplicate) {
                        confidentExisting = candidate
                        break
                    }
                }

                if (confidentExisting != null) {
                    val existing = confidentExisting
                    if (isTxFrozen(existing)) {
                        return ProcessingResult(
                            success = false,
                            reason = "Matched transaction is frozen",
                            intentionallySkipped = true
                        )
                    }
                    if (existing.isDeleted) {
                        if (restoreDeleted) {
                            transactionRepository.deleteTransaction(existing, hardDelete = true, bypassDemo = true)
                        } else {
                            Log.d(TAG, "Skipping deleted cross-channel duplicate: ${entity.transactionHash}")
                            return ProcessingResult(false, reason = "Transaction was previously deleted")
                        }
                    } else {
                        val existingIsEmail = EmailChannelTag.isEmailSender(existing.smsSender)
                        if (!incomingIsEmail && existingIsEmail) {
                            // SMS always takes priority over Email automatically: SMS becomes the
                            // winner and the previously stored Email row becomes a linked duplicate.
                            supersededEmailWinner = existing
                        } else {
                            linkedDuplicateOfId = existing.duplicateOfId ?: existing.id
                        }
                    }
                }
            }

            // Cross-bank 12-digit UPI reference duplicate (e.g. GPay SMS + Bank SMS)
            if (linkedDuplicateOfId == null && supersededEmailWinner == null) {
                val upiWinner = transactionRepository.findPotentialDuplicates(entity)
                    .firstOrNull { !it.isDeleted && it.duplicateOfId == null }
                if (upiWinner != null) {
                    if (isTxFrozen(upiWinner)) {
                        return ProcessingResult(
                            success = false,
                            reason = "Matched transaction is frozen",
                            intentionallySkipped = true
                        )
                    }
                    val incomingIsEmail = EmailChannelTag.isEmailSender(entity.smsSender)
                    val upiWinnerIsEmail = EmailChannelTag.isEmailSender(upiWinner.smsSender)
                    if (!incomingIsEmail && upiWinnerIsEmail) {
                        supersededEmailWinner = upiWinner
                    } else {
                        linkedDuplicateOfId = upiWinner.id
                    }
                }
            }

            // Check for custom merchant mapping
            val customCategory = merchantMappingRepository.getCategoryForMerchant(entity.merchantName)
                ?.takeIf { mappingFits(database.categoryDao().getCategoryByName(it)?.isIncome, entity.transactionType) }
            val entityWithMapping = if (customCategory != null) {
                Log.d(TAG, "Found custom category mapping: ${entity.merchantName} -> $customCategory")
                entity.copy(category = customCategory)
            } else {
                entity
            }

            // Apply rule engine to the transaction
            val activeRules = ruleRepository.getActiveRulesByType(entityWithMapping.transactionType)
            val recordLocationEnabled = userPreferencesRepository.recordTransactionLocation.first()
            val currentLocation = if (LocationFlavorBehavior.supportsBackgroundSmsLocation && recordLocationEnabled) {
                transactionLocationRepository.getCurrentLocation()?.let { it.latitude to it.longitude }
            } else {
                null
            }
            val categoryMap = database.categoryDao().getAllCategoriesList().associateBy { it.name }
            val compatibilityCheck: (String, TransactionType) -> Boolean = { categoryName, type ->
                isCategoryNameCompatibleWithType(categoryName, categoryMap, type)
            }

            // Check if this transaction should be blocked (do not block linked duplicates explicitly linked)
            val blockingRule = if (linkedDuplicateOfId == null) {
                ruleEngine.shouldBlockTransaction(
                    transaction = entityWithMapping,
                    smsText = smsBody,
                    rules = activeRules,
                    location = currentLocation
                )
            } else null

            if (blockingRule != null) {
                Log.d(TAG, "Transaction blocked by rule: ${blockingRule.name}")
                return ProcessingResult(false, reason = "Blocked by rule: ${blockingRule.name}", blockedByRule = true)
            }

            val (entityWithRules, ruleApplications) = ruleEngine.evaluateRules(
                transaction = entityWithMapping,
                smsText = smsBody,
                rules = activeRules,
                location = currentLocation,
                categoryCompatibilityCheck = compatibilityCheck
            )

            if (ruleApplications.isNotEmpty()) {
                Log.d(TAG, "Applied ${ruleApplications.size} rules to transaction")
            }

            // Linked duplicates do not advance subscriptions or carry real ledger impact.
            val matchedSubscription = if (linkedDuplicateOfId == null) {
                subscriptionRepository.matchTransactionToSubscription(entityWithRules)
            } else null
            val repricedSubscription = if (linkedDuplicateOfId == null && matchedSubscription == null) {
                subscriptionRepository.priceChangedSubscriptionFor(entityWithRules)
            } else null
            val baseEntity = if (matchedSubscription != null) {
                Log.d(TAG, "Matched subscription ${matchedSubscription.id}")
                entityWithRules.copy(isRecurring = true)
            } else {
                entityWithRules
            }

            val isTrackingOnly = trackingOnlyAccountsStore.isTrackingOnly(
                baseEntity.bankName,
                baseEntity.accountNumber?.takeLast(4),
                linkedAccountLast4
            )

            val ruleSetsNeedsOrWants = ruleApplications.tagChanges().first.any {
                it.equals("NEEDS", ignoreCase = true) || it.equals("WANTS", ignoreCase = true)
            }
            val needsReviewType = baseEntity.transactionType in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)
            val isTagReviewed = !needsReviewType || ruleSetsNeedsOrWants || linkedDuplicateOfId != null

            val finalEntity = baseEntity.copy(
                excludedFromAnalytics = isTrackingOnly || baseEntity.excludedFromAnalytics,
                isTagReviewed = isTagReviewed,
                duplicateOfId = linkedDuplicateOfId
            )

            val shouldAdvanceSubscription = matchedSubscription != null &&
                linkedDuplicateOfId == null &&
                supersededEmailWinner?.isRecurring != true
            val rowId = if (shouldAdvanceSubscription) {
                // Atomicity: advance the billing cycle only if the charge row commits.
                // Insert returning -1L (duplicate hash) or a throw must leave
                // next_payment_date untouched. Callees are DAO passthroughs; no
                // nested transactions.
                database.withTransaction {
                    val id = transactionRepository.insertTransaction(finalEntity)
                    if (id != -1L) {
                        subscriptionRepository.recordCharge(matchedSubscription!!, finalEntity.dateTime.toLocalDate())
                    }
                    id
                }
            } else {
                transactionRepository.insertTransaction(finalEntity)
            }
            if (rowId != -1L) {
                Log.d(TAG, "Saved new transaction with ID: $rowId${if (finalEntity.isRecurring) " (Recurring)" else ""}")

                when (val locChange = ruleApplications.locationChange()) {
                    is LocationRuleChange.Set -> {
                        transactionLocationRepository.saveLocation(rowId, locChange.latitude, locChange.longitude)
                    }
                    LocationRuleChange.Clear -> {
                        // Rule explicitly cleared location; skip auto-capture.
                    }
                    null -> {
                        if (LocationFlavorBehavior.supportsBackgroundSmsLocation && recordLocationEnabled) {
                            transactionLocationRepository.captureAndSaveCurrentLocation(rowId)
                        }
                    }
                }

                // Save rule applications if any rules were applied. The engine ran
                // before the insert, so each application still carries the entity's
                // placeholder id of 0 — remap to the real row id, as the SMS worker
                // does, or the FK on rule_applications.transaction_id rejects the write
                // and the throw skips the tag/balance/widget work below.
                val (ruleAdd, ruleRemove) = if (ruleApplications.isNotEmpty()) {
                    ruleRepository.saveRuleApplications(
                        ruleApplications.map { it.copy(transactionId = rowId.toString()) }
                    )
                    ruleApplications.tagChanges()
                } else {
                    emptyList<String>() to emptyList<String>()
                }

                val addTags = ruleAdd.toMutableList()
                val removeTags = ruleRemove.toMutableList()

                // For EXPENSE or CREDIT transactions, ensure mandatory NEEDS or WANTS tag is present
                if (finalEntity.transactionType in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)) {
                    val hasNeeds = addTags.any { it.equals("NEEDS", ignoreCase = true) }
                    val hasWants = addTags.any { it.equals("WANTS", ignoreCase = true) }
                    if (!hasNeeds && !hasWants) {
                        val cat = categoryRepository.getCategoryByName(finalEntity.category)
                        val defaultTag = cat?.defaultTag ?: "WANTS"
                        addTags.add(defaultTag)
                    }
                }

                if (addTags.isNotEmpty() || removeTags.isNotEmpty()) {
                    tagRepository.applyTagChanges(rowId, addTags, removeTags)
                }

                if (finalEntity.duplicateOfId != null) {
                    Log.d(TAG, "Saved linked duplicate transaction ID=$rowId -> winner=${finalEntity.duplicateOfId}")
                    return ProcessingResult(
                        success = false,
                        transactionId = rowId,
                        reason = "Duplicate transaction",
                        mergedDuplicate = true
                    )
                }

                if (supersededEmailWinner != null) {
                    transactionRepository.demoteWinnerToNewWinner(
                        oldWinnerId = supersededEmailWinner.id,
                        newWinnerId = rowId
                    )
                    accountBalanceRepository.removeSmsTransactionBalances(supersededEmailWinner.id)
                    Log.d(TAG, "Promoted SMS tx ID=$rowId over Email tx ID=${supersededEmailWinner.id}")
                }

                // Process balance updates
                processBalanceUpdate(parsedTransaction, finalEntity, rowId)

                // Trigger widget refresh for the transaction-derived widgets
                com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(appContext)

                return ProcessingResult(
                    true,
                    transactionId = rowId,
                    priceChange = repricedSubscription?.let { PriceChange(it.merchantName, it.amount) }
                )
            } else {
                Log.d(TAG, "Transaction already exists (duplicate): ${entity.transactionHash}")
                return ProcessingResult(false, reason = "Duplicate transaction")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error saving transaction: ${e.message}")
            return ProcessingResult(false, reason = e.message, failed = true)
        }
    }

    private suspend fun processBalanceUpdate(
        parsedTransaction: ParsedTransaction,
        entity: TransactionEntity,
        rowId: Long
    ) {
        if (parsedTransaction.accountLast4 == null) {
            // Mobile-money wallets (eMola, M-Pesa Mozambique) have no per-account
            // number — the whole wallet is one account. Derive a single service-level
            // account row from the running balance the SMS carries, so the wallet shows
            // up as an account and counts toward the total balance.
            if (parsedTransaction.isMobileWallet && parsedTransaction.balance != null) {
                upsertWalletBalance(parsedTransaction, entity, rowId)
            }
            return
        }

        val isFromCard = parsedTransaction.isFromCard

        val targetAccountLast4: String? = if (isFromCard) {
            val card = cardRepository.cardForSms(
                bankName = parsedTransaction.bankName,
                cardLast4 = parsedTransaction.accountLast4 ?: return,
                type = parsedTransaction.type.toEntityType(),
                smsBody = parsedTransaction.smsBody,
                balance = parsedTransaction.balance,
                date = LocalDateTime.ofInstant(
                    Instant.ofEpochMilli(parsedTransaction.timestamp),
                    ZoneId.systemDefault()
                )
            )

            when {
                card.cardType == CardType.CREDIT -> parsedTransaction.accountLast4
                card.cardType == CardType.DEBIT && card.accountLast4 != null -> card.accountLast4
                else -> parsedTransaction.accountLast4
            }
        } else {
            parsedTransaction.accountLast4
        }

        if (targetAccountLast4 != null) {
            val isCreditCard = (parsedTransaction.type.toEntityType() == TransactionType.CREDIT) ||
                    parsedTransaction.accountLast4?.let {
                        cardRepository.getCard(parsedTransaction.bankName, it)?.cardType
                    } == CardType.CREDIT

            val existingAccount = accountBalanceRepository.getLatestBalance(
                parsedTransaction.bankName,
                targetAccountLast4
            )

            val resolvedIsCreditCard = BalanceCalculator.resolvedIsCreditCard(isCreditCard, existingAccount)

            // A debit-style SMS on a credit card states what is available, not owed (#1697).
            val statedBalance = BalanceCalculator.statedBalanceOf(
                parsedTransaction.balance, parsedTransaction.type.toEntityType(), parsedTransaction.creditLimit != null, resolvedIsCreditCard
            )
            if (statedBalance == null && parsedTransaction.balance != null && rowId != -1L) {
                transactionRepository.clearBalanceAfter(rowId)
            }

            // The account keeps its own currency; a foreign-currency spend isn't
            // added to it (see BalanceCalculator.balanceAfter).
            val accountCurrency = existingAccount?.currency
                ?: parsedTransaction.accountCurrency
                ?: parsedTransaction.currency
            // Moves from the balance just before this SMS in time, not the newest
            // row, the same rule as the inbox scan (#982).
            accountBalanceRepository.insertSmsTransactionBalance(
                parsedTransaction.bankName, targetAccountLast4, entity.dateTime
            ) { before ->
                val newBalance = BalanceCalculator.balanceAfter(
                    explicitBalance = statedBalance,
                    // A loan account's balance is owed too: a payment lowers it (#792).
                    isCreditCard = resolvedIsCreditCard || existingAccount?.isLoan == true,
                    transactionType = BalanceCalculator.ownLegType(
                        parsedTransaction.type.toEntityType(), entity, parsedTransaction.bankName, targetAccountLast4
                    ),
                    transactionAmount = parsedTransaction.amount,
                    transactionCurrency = parsedTransaction.currency,
                    accountCurrency = accountCurrency,
                    currentBalance = before
                )

                // Credit-card SMS report the AVAILABLE limit, not the total. The UI derives
                // available = creditLimit − balance, so store total = available + outstanding
                // (the post-transaction balance) to keep that math correct. Falls back to the
                // existing stored limit when the SMS carries no limit. (#486)
                val resolvedCreditLimit = if (resolvedIsCreditCard && parsedTransaction.creditLimit != null) {
                    parsedTransaction.creditLimit!! + newBalance
                } else {
                    existingAccount?.creditLimit
                }

                AccountBalanceEntity(
                    bankName = parsedTransaction.bankName,
                    accountLast4 = targetAccountLast4,
                    balance = newBalance,
                    timestamp = entity.dateTime,
                    transactionId = if (rowId != -1L) rowId else null,
                    creditLimit = resolvedCreditLimit,
                    isCreditCard = resolvedIsCreditCard,
                    smsSource = parsedTransaction.smsBody.take(500),
                    sourceType = "TRANSACTION",
                    accountType = BalanceCalculator.preservedAccountType(existingAccount),
                    currency = accountCurrency,
                    profileId = existingAccount?.profileId ?: ProfileEntity.PERSONAL_ID,
                    alias = existingAccount?.alias,
                    lowBalanceThreshold = existingAccount?.lowBalanceThreshold
                ).withAccountFieldsOf(existingAccount)
            }
            Log.d(TAG, "Saved balance update for ${parsedTransaction.bankName} **$targetAccountLast4")
        }
    }

    /**
     * Derives a single service-level account row for a mobile-money wallet
     * (eMola, M-Pesa Mozambique). These SMS carry the running balance but no
     * per-account number, so the account is keyed on bankName with the
     * [AccountBalanceEntity.WALLET_ACCOUNT_MARKER] sentinel and the balance is
     * taken straight from the SMS (never a card, never credit).
     */
    private suspend fun upsertWalletBalance(
        parsedTransaction: ParsedTransaction,
        entity: TransactionEntity,
        rowId: Long
    ) {
        val balance = parsedTransaction.balance ?: return
        if (accountBalanceRepository.manualAccountRejectsSmsBalance(
                parsedTransaction.bankName,
                AccountBalanceEntity.WALLET_ACCOUNT_MARKER,
                parsedTransaction.accountCurrency ?: parsedTransaction.currency
            )
        ) return
        val existingAccount = accountBalanceRepository.getLatestBalance(
            parsedTransaction.bankName,
            AccountBalanceEntity.WALLET_ACCOUNT_MARKER
        )

        val balanceEntity = AccountBalanceEntity(
            bankName = parsedTransaction.bankName,
            accountLast4 = AccountBalanceEntity.WALLET_ACCOUNT_MARKER,
            balance = balance,
            timestamp = entity.dateTime,
            transactionId = if (rowId != -1L) rowId else null,
            creditLimit = null,
            isCreditCard = false,
            smsSource = parsedTransaction.smsBody.take(500),
            sourceType = "TRANSACTION",
            accountType = BalanceCalculator.preservedAccountType(existingAccount),
            // The balance is in the account's currency, which can differ from the spend's.
            currency = parsedTransaction.accountCurrency ?: parsedTransaction.currency,
            profileId = existingAccount?.profileId ?: ProfileEntity.PERSONAL_ID,
            alias = existingAccount?.alias,
            lowBalanceThreshold = existingAccount?.lowBalanceThreshold
        ).withAccountFieldsOf(existingAccount)

        accountBalanceRepository.insertBalance(balanceEntity)
        accountBalanceRepository.anchorManualBalanceToSms(
            parsedTransaction.bankName,
            AccountBalanceEntity.WALLET_ACCOUNT_MARKER,
            balance,
            balanceEntity.currency,
            entity.dateTime
        )
        Log.d(TAG, "Saved wallet balance for ${parsedTransaction.bankName}")
    }
}
