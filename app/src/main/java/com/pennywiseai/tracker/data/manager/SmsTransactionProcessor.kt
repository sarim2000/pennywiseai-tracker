package com.pennywiseai.tracker.data.manager

import android.content.Context
import android.util.Log
import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.bank.BankParserFactory
import com.pennywiseai.parser.core.bank.BaseIndianBankParser
import com.pennywiseai.tracker.core.TransactionWidgets
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.CardType
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.email.BankEmailSenders
import com.pennywiseai.tracker.data.events.TransactionEvents
import com.pennywiseai.tracker.data.events.TransactionOrigin
import com.pennywiseai.tracker.data.ledger.BalanceCalculator
import com.pennywiseai.tracker.data.ledger.cashWallets
import com.pennywiseai.tracker.data.ledger.routeAtmToCashWallet
import com.pennywiseai.tracker.data.ledger.walletLeg
import com.pennywiseai.tracker.data.mapper.atEnqueuedAccount
import com.pennywiseai.tracker.data.mapper.keptOnTrackedAccount
import com.pennywiseai.tracker.data.mapper.movedOntoManualAccount
import com.pennywiseai.tracker.data.mapper.toEntity
import com.pennywiseai.tracker.data.mapper.toEntityType
import com.pennywiseai.tracker.data.mapper.withBalanceOf
import com.pennywiseai.tracker.data.notification.BankNotificationConfig
import com.pennywiseai.tracker.data.preferences.BankAccountMergeStore
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.preferences.ScanPreferences
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.CardRepository
import com.pennywiseai.tracker.data.repository.MerchantMappingRepository
import com.pennywiseai.tracker.data.repository.SubscriptionRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.data.repository.cardForSms
import com.pennywiseai.tracker.data.repository.mappingFits
import com.pennywiseai.tracker.domain.model.rule.tagChanges
import com.pennywiseai.tracker.domain.repository.RuleRepository
import com.pennywiseai.tracker.domain.service.RuleEngine
import com.pennywiseai.tracker.domain.spending.MoneyAlertRules
import com.pennywiseai.tracker.utils.Money
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.toJavaLocalDateTime
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Saves one transaction as it arrives: a live SMS, a bank notification or a
 * confirmed taught message. The inbox scan keeps its own save path in
 * worker/smsscan on purpose: it replaces UPI duplicates, reads rules from a
 * per-scan cache and defers balances, since its parsers save out of order.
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
    private val database: PennyWiseDatabase,
    private val moneyAlerts: MoneyAlerts,
    private val transactionWidgets: TransactionWidgets,
    private val scanPreferences: ScanPreferences,
    private val transactionEvents: TransactionEvents,
    private val smsTransferLinker: SmsTransferLinker,
    private val cardBillMatcher: CardBillMatcher
) {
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
        /** True when saving threw, so nothing was decided about this message and it's worth keeping. */
        val failed: Boolean = false,
        /** True when one of the user's blocking rules stopped it: they don't want it saved, so it isn't offered either. */
        val blockedByRule: Boolean = false
    ) {
        /** Nothing left to do for this message, so a queued copy of it needn't be tried again. */
        val settled: Boolean get() = success || intentionallySkipped || blockedByRule
    }

    /** Bill [subscriptionId], [subscriptionName], bills [previousAmount]; the saved charge carries the new amount and currency. */
    data class PriceChange(val subscriptionId: Long, val subscriptionName: String, val previousAmount: BigDecimal)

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
        timestamp: Long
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
            if (parsedTransaction == null) {
                return ProcessingResult(false, reason = "Could not parse transaction from SMS")
            }

            Log.d(TAG, "Parsed transaction: ${parsedTransaction.amount} from ${parsedTransaction.bankName}")

            // Save the transaction
            return saveParsedTransaction(parsedTransaction, body)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "Error processing SMS", e)
            return ProcessingResult(false, reason = e.message)
        }
    }

    /** Whether the payment in [parsed] is already saved from another message about it, such as the bank's SMS. */
    suspend fun isBookedElsewhere(parsed: ParsedTransaction): Boolean =
        transactionRepository.isBookedByOtherChannel(bankAccountMerges.resolve(parsed).toEntity(), bankAccountMerges::resolve)

    /**
     * Records a bank's balance-only alert (no transaction in it), e.g. HDFC's daily balance email.
     * Returns false when [body] isn't one. A re-read alert (same account, time and balance) is not stored twice.
     */
    suspend fun saveBalanceAlert(sender: String, body: String, timestamp: Long): Boolean {
        val parser = BankParserFactory.getParsers(sender).filterIsInstance<BaseIndianBankParser>()
            .firstOrNull { it.isBalanceUpdateNotification(body) } ?: return false
        val info = parser.parseBalanceUpdate(body) ?: return false
        val at = info.asOfDate?.toJavaLocalDateTime()
            ?: LocalDateTime.ofInstant(Instant.ofEpochMilli(timestamp), ZoneId.systemDefault())
        BankAccountMergeStore.mutationMutex.withLock {
            val currency = parser.getCurrency()
            val suffix = info.accountLast4?.let { bankAccountMerges.resolveSuffix(info.bankName, currency, it) }
            if (ignoredAccountsStore.isIgnored(info.bankName, suffix)) return true
            val account = suffix ?: "XXXX"
            val latest = accountBalanceRepository.getLatestBalance(info.bankName, account)
            if (latest?.timestamp == at && latest.balance.compareTo(info.balance) == 0) return true
            accountBalanceRepository.insertBalanceUpdate(info.bankName, account, info.balance, at,
                // Named, or a full SMS rescan wipes it as one it can read again.
                sourceType = AccountBalanceEntity.SOURCE_EMAIL.takeIf { BankEmailSenders.isEmailSender(sender) }, currency = currency,
                // It can come after payments made since, whose balances were worked out without it.
                rebaseLater = true)
        }
        return true
    }

    /**
     * Whether a bank app's notification is a charge already saved. Two layers: the exact
     * transaction hash (the same value the SMS path stores), so identical bodies dedup, then
     * the same bank, merchant and amount within two minutes, for the same charge whose sender
     * or text differs (an SMS, or the app posting it again). The account compared is the saved
     * row's as parsed, not where a rule moved it.
     */
    suspend fun isNotificationBooked(sender: String, body: String, timestamp: Long): Boolean {
        val incoming = BankParserFactory.getParsers(sender)
            .firstNotNullOfOrNull { it.parse(body, sender, timestamp) }?.toEntity() ?: return false
        if (transactionRepository.getTransactionByHash(incoming.transactionHash) != null) return true
        return transactionRepository.getTransactionByAmountAndDate(
            incoming.amount, incoming.dateTime.minusMinutes(2), incoming.dateTime.plusMinutes(2)
        ).any { saved ->
            // Two of the app's own notifications with their own references are two payments.
            val otherPayment = saved.smsSender in BankNotificationConfig.notificationAliases &&
                !saved.reference.isNullOrBlank() && !incoming.reference.isNullOrBlank() &&
                saved.reference != incoming.reference
            !otherPayment && TransactionDeduplication.isSameSourceCharge(saved, incoming)
        }
    }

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
        /** Set when identical text can be a new payment: only a row this close in time is this SMS. See TaughtMessageBooker. */
        sameEventWindow: java.time.Duration? = null
    ): ProcessingResult = BankAccountMergeStore.mutationMutex.withLock {
        // One lock across the SMS receiver and the notification listener: a bank
        // that texts and pushes at the same moment would otherwise let both pass
        // the duplicate check before either insert lands.
        try {
            val parsedMessage = bankAccountMerges.withNumberlessAccount(parsedInput) {
                accountBalanceRepository.getAllLatestBalancesOnce().map { it.bankName to it.accountLast4 }
            }
            val parsedTransaction = bankAccountMerges.resolve(parsedMessage)
            // The account came from the user's choice (#801), not from the message.
            val accountFilledIn = parsedMessage !== parsedInput
            // Convert to entity
            val entity = parsedTransaction.toEntity()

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
                if (existingTransaction.isDeleted) {
                    Log.d(TAG, "Skipping previously deleted transaction with hash: ${entity.transactionHash}")
                    return ProcessingResult(false, reason = "Transaction was previously deleted", intentionallySkipped = true)
                }
                // Transaction already exists and not deleted - normal deduplication
                Log.d(TAG, "Transaction already exists: ${entity.transactionHash}")
                return ProcessingResult(false, reason = "Duplicate transaction", intentionallySkipped = true)
            }

            // Same SMS already stored under an older hash (a parser fix changed the
            // amount): never insert it twice, and repair a known-bad amount. (#886)
            entity.smsBody?.let { body ->
                val sameSms = if (sameEventWindow != null) {
                    transactionRepository.getAnyBySmsAround(body, entity.smsSender, entity.dateTime, sameEventWindow)
                } else {
                    transactionRepository.getAnyBySms(body, entity.smsSender)
                }
                sameSms?.let { stored ->
                    if (!stored.isDeleted && TransactionDeduplication.isParseArtifact(stored, entity)) {
                        transactionRepository.correctParsedAmount(stored, entity)
                    }
                    return ProcessingResult(false, reason = "Duplicate transaction", intentionallySkipped = true)
                }
            }

            // Same charge already booked from the bank's other channel (SMS vs app
            // notification, SMS vs alert email). Runs under saveLock, together with
            // the insert below. Email lags the SMS by minutes, so its window is wider;
            // a row with the same reference number is the same charge up to a day apart.
            // The bank's other message may name a card of this account.
            val seenAs = if (accountFilledIn) entity.copy(accountNumber = null) else entity
            if (transactionRepository.isBookedByOtherChannel(seenAs, bankAccountMerges::resolve)) {
                Log.d(TAG, "Already booked from the other channel: ${entity.transactionHash}")
                return ProcessingResult(false, reason = "Duplicate transaction", intentionallySkipped = true)
            }

            // Check for custom merchant mapping
            val customCategory = merchantMappingRepository.getCategoryForMerchant(entity.merchantName)
                ?.takeIf { mappingFits(database.categoryDao().getCategoryByName(it)?.isIncome, entity.transactionType) }
            val mapped = if (customCategory != null) {
                Log.d(TAG, "Found custom category mapping: ${entity.merchantName} -> $customCategory")
                entity.copy(category = customCategory)
            } else {
                entity
            }
            // Before the rules, so a user rule still has the last word.
            val entityWithMapping = if (scanPreferences.atmCashToWallet.first()) {
                mapped.routeAtmToCashWallet(
                    accountBalanceRepository.getAllLatestBalancesOnce().cashWallets(),
                    linkedAccountLast4 ?: mapped.accountNumber
                )
            } else {
                mapped
            }

            // Apply rule engine to the transaction
            val activeRules = ruleRepository.getActiveRulesByType(entityWithMapping.transactionType)
            val merchantAliases = ruleRepository.getMerchantAliases()

            // Check if this transaction should be blocked
            val blockingRule = ruleEngine.shouldBlockTransaction(
                entityWithMapping,
                smsBody,
                activeRules,
                merchantAliases
            )

            if (blockingRule != null) {
                Log.d(TAG, "Transaction blocked by rule: ${blockingRule.name}")
                return ProcessingResult(false, reason = "Blocked by rule: ${blockingRule.name}", blockedByRule = true)
            }

            val (entityWithRules, ruleApplications) = ruleEngine.evaluateRules(
                entityWithMapping,
                smsBody,
                activeRules,
                merchantAliases
            )

            if (ruleApplications.isNotEmpty()) {
                Log.d(TAG, "Applied ${ruleApplications.size} rules to transaction")
            }

            // Check if this transaction matches an active subscription. One due
            // now at a different price is only offered on the alert, never applied.
            val matchedSubscription = subscriptionRepository.matchTransactionToSubscription(entityWithRules)
            val repricedSubscription = if (matchedSubscription == null) {
                subscriptionRepository.priceChangedSubscriptionFor(entityWithRules)
            } else null
            val finalEntity = if (matchedSubscription != null) {
                Log.d(TAG, "Matched subscription ${matchedSubscription.id}")
                entityWithRules.copy(isRecurring = true)
            } else {
                entityWithRules
            }.keptOnTrackedAccount(parsedTransaction, ::isTrackedAccount).withBalanceOf(parsedTransaction)

            // The bank leg moves in processBalanceUpdate below. A Cash wallet on the
            // receiving end is a manual account, derived from its rows: pin its
            // opening first or the recompute after the insert absorbs this row.
            val walletLeg = finalEntity.walletLeg()
            // Likewise a manual account a rule moved the row onto, or the user chose for the message.
            val manualTarget = finalEntity.movedOntoManualAccount(if (accountFilledIn) parsedInput.copy(isFromCard = false) else parsedTransaction, accountBalanceRepository::isManualAccount)
            val manualAccounts = listOfNotNull(walletLeg, manualTarget).distinct()

            // A rule may have moved the row to another account or changed its type: the
            // balance follows it as the inbox scan does, so that account moves by the saved
            // type and amount, and the SMS's balance, which is the source account's, isn't
            // written onto it. A routed ATM withdrawal still debits the bank as the SMS's own type.
            val bankView = if (walletLeg != null && entityWithMapping !== mapped) {
                finalEntity.copy(transactionType = mapped.transactionType)
            } else {
                finalEntity
            }
            // A manual account it moved onto is recomputed from its rows instead.
            val balanceInput = if (manualTarget != null) null else parsedTransaction.atEnqueuedAccount(parsedTransaction, bankView)

            // A retry skips a saved row by hash, so everything the row brings with it commits
            // with it: a failure or a killed app leaves nothing behind and the message can be retried.
            var fellLow: AccountBalanceEntity? = null
            val rowId = database.withTransaction {
                manualAccounts.forEach { (bank, account) ->
                    accountBalanceRepository.ensureManualOpening(bank, account)
                }
                val id = transactionRepository.insertTransaction(finalEntity)
                if (id != -1L) {
                    matchedSubscription?.let { subscriptionRepository.recordCharge(it, finalEntity.dateTime.toLocalDate()) }
                    manualAccounts.forEach { (bank, account) ->
                        accountBalanceRepository.settleManualBalance(bank, account, finalEntity)
                    }
                    // The engine ran before the insert, so each application still carries the
                    // entity's placeholder id of 0: remap to the real row id, or the FK on
                    // rule_applications.transaction_id rejects the write.
                    if (ruleApplications.isNotEmpty()) {
                        ruleRepository.saveRuleApplications(
                            ruleApplications.map { it.copy(transactionId = id.toString()) }
                        )
                        // ADD_TAG / REMOVE_TAG live in the tag table, not on the row (#748).
                        val (add, remove) = ruleApplications.tagChanges()
                        if (add.isNotEmpty() || remove.isNotEmpty()) tagRepository.applyTagChanges(id, add, remove)
                    }
                    balanceInput?.let {
                        fellLow = processBalanceUpdate(
                            it.account.copy(type = it.type, amount = it.amount),
                            finalEntity,
                            id,
                            smsType = parsedTransaction.type
                        )
                    }
                }
                id
            }
            if (rowId != -1L) {
                Log.d(TAG, "Saved new transaction with ID: $rowId${if (finalEntity.isRecurring) " (Recurring)" else ""}")

                // Apart from the save: a notification that fails mustn't report the SMS as failed.
                fellLow?.let { account ->
                    runCatching { moneyAlerts.showLowBalance(account) }
                        .onFailure { Log.e(TAG, "Low-balance alert failed", it) }
                }

                // A transfer to or from your other account at this bank moves that one too,
                // unless that account's own SMS for the money is here; this SMS may be that one.
                // The row is saved: a failed link mustn't report it failed, as a retry skips it.
                try {
                    smsTransferLinker.settleLocked(rowId)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w(TAG, "Transfer link failed for $rowId: ${e.message}")
                }

                // The debit a card's earlier "payment received" was waiting for (#1888)? Before the
                // widgets and the budget alert read it.
                try {
                    cardBillMatcher.matchRecent()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w(TAG, "Card bill matching failed for $rowId: ${e.message}")
                }

                // Trigger widget refresh for the transaction-derived widgets
                transactionWidgets.refresh()
                // Every live path saves here (SMS, bank notifications, their retries); the inbox scan doesn't.
                moneyAlerts.onTransactionSaved()
                transactionEvents.onSaved(
                    finalEntity.transactionType,
                    TransactionOrigin.BANK_MESSAGE,
                    money = Money(finalEntity.amount, finalEntity.currency)
                )

                return ProcessingResult(
                    true,
                    transactionId = rowId,
                    priceChange = repricedSubscription?.let { PriceChange(it.id, it.merchantName, it.amount) }
                )
            } else {
                Log.d(TAG, "Transaction already exists (duplicate): ${entity.transactionHash}")
                return ProcessingResult(false, reason = "Duplicate transaction", intentionallySkipped = true)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "Error saving transaction: ${e.message}")
            return ProcessingResult(false, reason = e.message, failed = true)
        }
    }

    private suspend fun isTrackedAccount(bankName: String, accountLast4: String): Boolean =
        accountBalanceRepository.getBalanceCountForAccount(bankName, accountLast4) > 0

    /** Returns the account when this SMS made it fall low (#509), to alert on once the save commits. */
    private suspend fun processBalanceUpdate(
        parsedTransaction: ParsedTransaction,
        entity: TransactionEntity,
        rowId: Long,
        // The SMS's own type says whether the card is a credit card; a rule's type
        // change moves the balance, not what kind of card it is.
        smsType: com.pennywiseai.parser.core.TransactionType = parsedTransaction.type
    ): AccountBalanceEntity? {
        if (parsedTransaction.accountLast4 == null) {
            // Mobile-money wallets (eMola, M-Pesa Mozambique) have no per-account
            // number — the whole wallet is one account. Derive a single service-level
            // account row from the running balance the SMS carries, so the wallet shows
            // up as an account and counts toward the total balance.
            return if (parsedTransaction.isMobileWallet && parsedTransaction.balance != null) {
                upsertWalletBalance(parsedTransaction, entity, rowId)
            } else {
                null
            }
        }

        val isFromCard = parsedTransaction.isFromCard

        val targetAccountLast4: String? = if (isFromCard) {
            val card = cardRepository.cardForSms(
                bankName = parsedTransaction.bankName,
                cardLast4 = parsedTransaction.accountLast4 ?: return null,
                type = smsType.toEntityType(),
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
            // The saved type: a rule's INCOME on a deposit some parsers send as CREDIT
            // isn't a card charge. A card made as credit above still counts as one.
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
                parsedTransaction.balance, smsType.toEntityType(), parsedTransaction.creditLimit != null, resolvedIsCreditCard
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
            var balanceBefore: BigDecimal? = null
            val savedBalance = accountBalanceRepository.insertSmsTransactionBalance(
                parsedTransaction.bankName, targetAccountLast4, entity.dateTime
            ) { before ->
                balanceBefore = before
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
            return savedBalance.takeIf { fellLow(statedBalance, existingAccount, balanceBefore, it) }
        }
        return null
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
    ): AccountBalanceEntity? {
        val balance = parsedTransaction.balance ?: return null
        if (accountBalanceRepository.manualAccountRejectsSmsBalance(
                parsedTransaction.bankName, AccountBalanceEntity.WALLET_ACCOUNT_MARKER, parsedTransaction.accountCurrency ?: parsedTransaction.currency
            )
        ) return null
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
        // A wallet the user also keeps by hand follows what its SMS states.
        accountBalanceRepository.anchorManualBalanceToSms(
            parsedTransaction.bankName, AccountBalanceEntity.WALLET_ACCOUNT_MARKER, balance, balanceEntity.currency, entity.dateTime
        )
        Log.d(TAG, "Saved wallet balance for ${parsedTransaction.bankName}")
        return balanceEntity.takeIf { fellLow(balance, existingAccount, existingAccount?.balance, it) }
    }

    /**
     * #509: whether the account just fell to its low-balance
     * threshold. Only on a balance the bank reported ([reported]): a derived one
     * can drift. Only when [saved] is the account's newest row: a delayed SMS
     * isn't its balance now. Credit cards and loans owe money, so "low" means nothing there.
     */
    private fun fellLow(
        reported: BigDecimal?,
        latest: AccountBalanceEntity?,
        before: BigDecimal?,
        saved: AccountBalanceEntity
    ): Boolean {
        if (reported == null || saved.isLiability) return false
        if (latest != null && saved.timestamp.isBefore(latest.timestamp)) return false
        return MoneyAlertRules.crossedLowBalance(before, saved.balance, saved.lowBalanceThreshold)
    }
}
