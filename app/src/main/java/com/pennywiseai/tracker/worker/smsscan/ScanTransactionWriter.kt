package com.pennywiseai.tracker.worker.smsscan

import android.util.Log
import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.bank.BaseIndianBankParser
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.CardType
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.UnrecognizedSmsEntity
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.ledger.BalanceCalculator
import com.pennywiseai.tracker.data.ledger.routeAtmToCashWallet
import com.pennywiseai.tracker.data.ledger.walletLeg
import com.pennywiseai.tracker.data.manager.SmsTransferLinker
import com.pennywiseai.tracker.data.manager.TransactionDeduplication
import com.pennywiseai.tracker.data.mapper.DeferredBalanceInput
import com.pennywiseai.tracker.data.mapper.atEnqueuedAccount
import com.pennywiseai.tracker.data.mapper.keptOnTrackedAccount
import com.pennywiseai.tracker.data.mapper.movedOntoManualAccount
import com.pennywiseai.tracker.data.mapper.toEntity
import com.pennywiseai.tracker.data.mapper.toEntityType
import com.pennywiseai.tracker.data.mapper.withBalanceOf
import com.pennywiseai.tracker.data.notification.BankNotificationConfig
import com.pennywiseai.tracker.data.preferences.BankAccountMergeStore
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.CardRepository
import com.pennywiseai.tracker.data.repository.SubscriptionRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.data.repository.UnrecognizedSmsRepository
import com.pennywiseai.tracker.data.repository.cardForSms
import com.pennywiseai.tracker.data.repository.mappingFits
import com.pennywiseai.tracker.data.trip.joinsTripOnScan
import com.pennywiseai.tracker.domain.model.rule.TransactionRule
import com.pennywiseai.tracker.domain.model.rule.tagChanges
import com.pennywiseai.tracker.domain.repository.RuleRepository
import com.pennywiseai.tracker.domain.service.RuleEngine
import com.pennywiseai.tracker.utils.CurrencyFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.toJavaLocalDateTime
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

private const val TAG = "OptimizedSmsReaderWorker"

/** Computed once in doWork, then read by every save for the rest of the scan. */
internal class ScanRunContext(
    /**
     * Merchant-name to custom category, preloaded once at scan start.
     * Previously: 1 DB read per transaction. Now: 1 DB read total, O(1) lookup per transaction.
     */
    val merchantCategories: Map<String, String>,

    /** Merchant name to the display alias the user gave it, for rules matching the shown name. */
    val merchantAliases: Map<String, String> = emptyMap(),

    /** Category name to its income flag, for [mappingFits]; preloaded with the mappings. */
    val categoryIsIncome: Map<String, Boolean>,

    /**
     * Rules preloaded by transaction type at scan start.
     * Previously: getActiveRulesByType DB call per transaction.
     * Now: one call per TransactionType (4 total), zero DB calls per transaction.
     */
    val rulesByType: Map<TransactionType, List<TransactionRule>>,

    /**
     * Typed accounts as they were before a force resync wiped their rebuildable
     * balance rows, keyed by (bank, last4). A user-chosen type (#792) lives only on
     * those rows, so the rebuild reads it from here and re-tags the account after.
     * Empty unless this run is a force resync.
     */
    val accountsBeforeRebuild: Map<Pair<String, String>, AccountBalanceEntity>,

    /**
     * When this run's force resync wiped the SMS balance rows, or null. Delta rows
     * created before it survived the wipe already holding the SMS effects being put
     * back; rows created after it (an expense added mid-rebuild) don't (#982).
     */
    val rebuildStartedAt: LocalDateTime?,

    /** (sender, body) of the SMS rows a rebuild deleted and is re-creating; empty otherwise. */
    val rebuiltMessages: Set<Pair<String, String>> = emptySet(),

    /**
     * (bank, last4) of every account that had a balance row when the scan started, taken
     * before a rebuild wipes any. A rule may move a row onto one of these whatever order
     * the messages come in; the deferred balance rows may not exist yet.
     */
    val trackedAccounts: Set<Pair<String, String>> = emptySet(),

    /** The ones of [trackedAccounts] shown as accounts: no linked debit card's leftover row. */
    val listedAccounts: Set<Pair<String, String>> = emptySet(),

    /** Cash wallets an ATM withdrawal is booked into (#1062); empty when that setting is off. */
    val atmCashWallets: List<AccountBalanceEntity> = emptyList(),
)

internal enum class SaveOutcome {
    SAVED,
    UPDATED_DUPLICATE,
    /** Already booked: same hash or SMS, the other channel, or a matching row. */
    SKIPPED_DUPLICATE,
    /** An ignored account or a blocking rule. */
    EXCLUDED,
    /** The save threw. */
    FAILED
}

internal data class DeferredBalanceUpdate(
    // Capture the rule-selected account, then check it again at consumption.
    val input: DeferredBalanceInput,
    val transactionId: Long
)

/**
 * The scan's save stage: everything that writes rows, called from one coroutine.
 *
 * Each entry point takes [BankAccountMergeStore.mutationMutex] itself and the pipeline never
 * holds it. The mutex is not reentrant, and a balance update must be sent outside it so the
 * consumer can drain a full channel.
 */
internal class ScanTransactionWriter(
    private val transactionRepository: TransactionRepository,
    private val subscriptionRepository: SubscriptionRepository,
    private val accountBalanceRepository: AccountBalanceRepository,
    private val cardRepository: CardRepository,
    private val ruleRepository: RuleRepository,
    private val ruleEngine: RuleEngine,
    private val tagRepository: TagRepository,
    private val unrecognizedSmsRepository: UnrecognizedSmsRepository,
    private val ignoredAccountsStore: IgnoredAccountsStore,
    private val database: PennyWiseDatabase,
    private val bankAccountMerges: BankAccountMergeStore,
    private val scanContext: ScanRunContext,
    /**
     * SMS rows this scan saved, and transfers it found already saved, for SmsTransferLinker
     * to settle once the scan ends: a transfer may move your other account at the same
     * bank, and an account's own SMS for that money takes such a move back.
     */
    private val rowsToSettle: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet(),
) {
    /** Cached at class level — eliminates a system call on every SMS timestamp conversion. */
    private val systemZone: ZoneId = ZoneId.systemDefault()

    /** Accounts this scan has filed a row under as the SMS's own, a rule's target or not. Saver only. */
    private val ownAccounts = HashSet<Pair<String, String>>()

    /** [ownAccounts] without debit cards, which are linked to an account rather than being one. */
    private val seenAccounts = HashSet<Pair<String, String>>()

    /**
     * A row an earlier scan saved but may not have settled: that scan can stop (a cancel,
     * the process dying) after saving and before it settles, and a later scan then skips
     * the message as booked. Both kinds count: a transfer that may move your other account,
     * and an account's own SMS for money in or out that may stand for one. Settling again
     * is safe: it pairs and writes the same legs.
     */
    private fun requeueTransferLink(stored: TransactionEntity) {
        if (stored.isDeleted || stored.smsBody == null) return
        if (stored.transactionType == TransactionType.TRANSFER && stored.transferPairId != null) return
        val bank = stored.bankName?.takeIf { SmsTransferLinker.linksAt(it) } ?: return
        val account = stored.accountNumber ?: return
        if (BalanceCalculator.ownLegType(stored.transactionType, stored, bank, account) in MOVES_ITS_ACCOUNT) {
            rowsToSettle += stored.id
        }
    }

    private fun Long.toLocalDateTime(): LocalDateTime =
        LocalDateTime.ofInstant(Instant.ofEpochMilli(this), systemZone)

    suspend fun saveBalanceNotification(
        info: BaseIndianBankParser.BaseBalanceUpdateInfo,
        currency: String,
        sms: ScannedSms
    ) = BankAccountMergeStore.mutationMutex.withLock {
        val suffix = info.accountLast4?.let { bankAccountMerges.resolveSuffix(info.bankName, currency, it) }
        // Balance-only notifications bypass saveTransaction, so apply the same account gates here.
        if (!ignoredAccountsStore.isIgnored(info.bankName, suffix)) {
            accountBalanceRepository.insertBalanceUpdate(
                bankName = info.bankName,
                accountLast4 = suffix ?: com.pennywiseai.tracker.data.ledger.MissingAccounts.UNKNOWN_NUMBER,
                balance = info.balance,
                timestamp = info.asOfDate?.toJavaLocalDateTime() ?: sms.timestamp.toLocalDateTime(),
                currency = currency
            )
        }
    }

    // ─── Stage 3b: Regular transactions ──────────────────────────────────────

    suspend fun saveTransaction(
        parsedInput: ParsedTransaction,
        sms: ScannedSms,
        stats: ProcessingStats,
        balanceUpdates: SendChannel<DeferredBalanceUpdate>
    ): SaveOutcome = try {
        var pendingBalance: DeferredBalanceUpdate? = null
        val outcome = BankAccountMergeStore.mutationMutex.withLock {
            coroutineScope {
                val parsedMessage = bankAccountMerges.withNumberlessAccount(parsedInput) {
                    // A card's leftover row looks like an account until a rebuild re-reads its card.
                    val leftovers = scanContext.trackedAccounts - scanContext.listedAccounts
                    scanContext.listedAccounts + seenAccounts +
                        (accountBalanceRepository.getAllLatestBalancesOnce().map { it.bankName to it.accountLast4 } - leftovers)
                }
                val parsed = bankAccountMerges.resolve(parsedMessage)
                // The account came from the user's choice (#801), not from the message.
                val accountFilledIn = parsedMessage !== parsedInput
                val entity = parsed.toEntity()

                // Same gate as the live receiver, including the linked account
                // behind a debit card (#826), so a rescan can't re-import what the
                // user excluded.
                val linkedAccountLast4 = if (parsed.isFromCard) {
                    parsed.accountLast4?.let {
                        cardRepository.getCard(parsed.bankName, it)?.accountLast4
                    }
                } else null
                if (ignoredAccountsStore.isIgnored(
                        entity.bankName,
                        entity.accountNumber,
                        linkedAccountLast4
                    )
                ) {
                    return@coroutineScope SaveOutcome.EXCLUDED
                }

                val hashDeferred = async { transactionRepository.getTransactionByHash(entity.transactionHash) }

                val customCategory = scanContext.merchantCategories[entity.merchantName]
                    ?.takeIf { mappingFits(scanContext.categoryIsIncome[it], entity.transactionType) }
                val unrouted = if (customCategory != null) entity.copy(category = customCategory) else entity
                // Before the rules, so a user rule still has the last word.
                val mapped = unrouted.routeAtmToCashWallet(scanContext.atmCashWallets, linkedAccountLast4 ?: unrouted.accountNumber)

                val activeRules = scanContext.rulesByType[mapped.transactionType] ?: emptyList()
                val isBlocked = ruleEngine.shouldBlockTransaction(mapped, sms.body, activeRules, scanContext.merchantAliases) != null

                hashDeferred.await()?.let { stored ->
                    requeueTransferLink(stored)
                    return@coroutineScope SaveOutcome.SKIPPED_DUPLICATE
                }

                // Same charge already booked from the bank's app notification. Only
                // banks that can arrive by notification pay for the lookup.
                // Deleted rows count too: a charge the user deleted after
                // its notification booked it must not return via the SMS.
                val otherChannel = if (entity.bankName in BankNotificationConfig.notificationBankNames) {
                    transactionRepository.getTransactionByAmountAndDateIncludingDeleted(
                        entity.amount,
                        entity.dateTime.minusMinutes(2),
                        entity.dateTime.plusMinutes(2)
                    )
                } else {
                    emptyList()
                }
                if (TransactionDeduplication.isBookedByOtherChannel(
                        // The bank's other message may name a card of this account.
                        if (accountFilledIn) entity.copy(accountNumber = null) else entity,
                        otherChannel, BankNotificationConfig.notificationAliases, bankAccountMerges::resolve
                    )
                ) {
                    return@coroutineScope SaveOutcome.SKIPPED_DUPLICATE
                }

                // The raw SMS is the stable identity: the hash includes the parsed
                // amount, so it shifts whenever a parser fix changes that amount.
                //  - a soft-deleted row means the user deleted it — don't resurrect (#703)
                //  - an active row means it's already booked — don't insert it twice,
                //    and repair an amount an older parser got wrong (#886)
                entity.smsBody?.let { body ->
                    transactionRepository.getAnyBySms(body, entity.smsSender)?.let { stored ->
                        if (!stored.isDeleted && TransactionDeduplication.isParseArtifact(stored, entity)) {
                            transactionRepository.correctParsedAmount(stored, entity)
                        }
                        requeueTransferLink(stored)
                        return@coroutineScope SaveOutcome.SKIPPED_DUPLICATE
                    }
                }

                if (isBlocked) {
                    stats.blocked.incrementAndGet()
                    return@coroutineScope SaveOutcome.EXCLUDED
                }

                // Before the rules: a scan's balance rows land after its rows, so the guard
                // below can't wait for them.
                parsed.accountLast4?.let {
                    ownAccounts += parsed.bankName to it
                    if (!parsed.isFromCard || parsed.type.toEntityType() == TransactionType.CREDIT) seenAccounts += parsed.bankName to it
                }
                val (withRules, ruleApps) = ruleEngine.evaluateRules(mapped, sms.body, activeRules, scanContext.merchantAliases)
                val matchedSub = subscriptionRepository.matchTransactionToSubscription(withRules)
                // The schedule advances only once the row commits (below) — a skipped
                // duplicate or failed insert must leave next_payment_date alone.
                val finalEntity = (if (matchedSub != null) withRules.copy(isRecurring = true) else withRules)
                    .keptOnTrackedAccount(parsed) { bank, account ->
                        (bank to account) in scanContext.trackedAccounts || (bank to account) in ownAccounts ||
                            accountBalanceRepository.getBalanceCountForAccount(bank, account) > 0
                    }
                    .withBalanceOf(parsed)
                // A routed ATM withdrawal still debits the bank as the SMS's own type;
                // the Cash wallet is a manual account, re-derived from its rows after
                // the write, with its opening pinned before so it can't absorb this row.
                val walletLeg = if (mapped !== unrouted) finalEntity.walletLeg() else null
                val bankView = if (walletLeg != null) finalEntity.copy(transactionType = unrouted.transactionType) else finalEntity
                // Likewise a manual account a rule moved the row onto, or the user chose for the message; it takes no SMS balance.
                val manualTarget = finalEntity.movedOntoManualAccount(if (accountFilledIn) parsedInput.copy(isFromCard = false) else parsed, accountBalanceRepository::isManualAccount)
                val manualAccounts = listOfNotNull(walletLeg, manualTarget).distinct()

                val duplicate = transactionRepository.findPotentialDuplicates(
                    if (accountFilledIn) finalEntity.copy(accountNumber = null) else finalEntity
                ).firstOrNull()
                if (duplicate != null) {
                    if (TransactionDeduplication.shouldReplaceWithIncoming(duplicate, finalEntity)) {
                        val replacement = finalEntity.copy(
                            id = duplicate.id,
                            transactionHash = duplicate.transactionHash,
                            isRecurring = duplicate.isRecurring || finalEntity.isRecurring,
                            createdAt = duplicate.createdAt,
                            // Loan and split-bill (#346) links belong to the row, not the SMS.
                            loanId = duplicate.loanId,
                            loanContribution = duplicate.loanContribution,
                            loanCredit = duplicate.loanCredit,
                            lentSharesTotal = duplicate.lentSharesTotal,
                            paysCard = duplicate.paysCard,
                            countsCardBill = duplicate.countsCardBill
                        )
                        database.withTransaction {
                            manualAccounts.forEach { (bank, account) ->
                                accountBalanceRepository.ensureManualOpening(bank, account)
                            }
                            transactionRepository.updateTransaction(replacement)
                            accountBalanceRepository.removeSmsTransactionBalances(duplicate.id, scanContext.rebuildStartedAt)
                            replaceRuleApplications(duplicate.id, ruleApps)
                            manualAccounts.forEach { (bank, account) ->
                                accountBalanceRepository.settleManualBalance(bank, account, replacement)
                            }
                        }
                        if (SmsTransferLinker.linksAt(replacement.bankName)) rowsToSettle += duplicate.id
                        val replacementView = replacement.copy(transactionType = bankView.transactionType)
                        pendingBalance = if (manualTarget != null) null else parsedMessage.atEnqueuedAccount(parsed, replacementView)?.let {
                            DeferredBalanceUpdate(it, duplicate.id)
                        }
                        return@coroutineScope SaveOutcome.UPDATED_DUPLICATE
                    }
                    return@coroutineScope SaveOutcome.SKIPPED_DUPLICATE
                }

                // Retry is blocked by the saved hash, so the row, manual balances
                // and subscription advance need to commit together.
                val rowId = database.withTransaction {
                    manualAccounts.forEach { (bank, account) ->
                        accountBalanceRepository.ensureManualOpening(bank, account)
                    }
                    // Only rows a rebuild deleted and re-creates stay out of a trip; a message never saved before joins.
                    val id = transactionRepository.insertTransaction(finalEntity, joinTrip = joinsTripOnScan(finalEntity.smsSender, finalEntity.smsBody, scanContext.rebuiltMessages))
                    if (id != -1L) {
                        matchedSub?.let { subscriptionRepository.recordCharge(it, finalEntity.dateTime.toLocalDate()) }
                        manualAccounts.forEach { (bank, account) ->
                            accountBalanceRepository.settleManualBalance(bank, account, finalEntity)
                        }
                    }
                    id
                }
                if (rowId == -1L) return@coroutineScope SaveOutcome.SKIPPED_DUPLICATE

                saveRuleApplications(rowId, ruleApps)
                if (SmsTransferLinker.linksAt(finalEntity.bankName)) rowsToSettle += rowId
                pendingBalance = if (manualTarget != null) null else parsedMessage.atEnqueuedAccount(parsed, bankView)?.let {
                    DeferredBalanceUpdate(it, rowId)
                }
                SaveOutcome.SAVED
            }
        }
        // Send outside the mutation lock so the balance consumer can drain a full channel.
        pendingBalance?.let { balanceUpdates.send(it) }
        outcome
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        Log.e(TAG, "Error saving transaction: ${e.message}")
        SaveOutcome.FAILED
    }

    private suspend fun replaceRuleApplications(
        transactionId: Long,
        ruleApps: List<com.pennywiseai.tracker.domain.model.rule.RuleApplication>
    ) {
        ruleRepository.deleteRuleApplicationsForTransaction(transactionId.toString())
        saveRuleApplications(transactionId, ruleApps)
    }

    private suspend fun saveRuleApplications(
        transactionId: Long,
        ruleApps: List<com.pennywiseai.tracker.domain.model.rule.RuleApplication>
    ) {
        if (ruleApps.isEmpty()) return
        ruleRepository.saveRuleApplications(
            ruleApps.map { it.copy(transactionId = transactionId.toString()) }
        )
        // ADD_TAG / REMOVE_TAG live in the tag table, not on the row (#748).
        val (add, remove) = ruleApps.tagChanges()
        if (add.isNotEmpty() || remove.isNotEmpty()) tagRepository.applyTagChanges(transactionId, add, remove)
    }

    // ─── Balance update ───────────────────────────────────────────────────────

    /** Takes the mutation lock itself; the pipeline's balance consumer never holds it. */
    suspend fun applyBalanceUpdate(update: DeferredBalanceUpdate) = BankAccountMergeStore.mutationMutex.withLock {
        processBalanceUpdate(update.input, update.transactionId)
    }

    private suspend fun processBalanceUpdate(
        input: DeferredBalanceInput,
        rowId: Long
    ) {
        // The transaction may have moved again since enqueue, including a merge
        // that invalidated its original short-mask mapping. Follow the saved row.
        val current = transactionRepository.getTransactionById(rowId) ?: return
        val parsed = input.forSavedTransaction(bankAccountMerges.resolve(input.account), current) ?: return
        val accountLast4 = parsed.accountLast4 ?: run {
            // Mobile-money wallets (eMola, M-Pesa Mozambique) have no per-account
            // number — the whole wallet is one account. Derive a service-level row
            // from the running balance so a full re-scan also creates it, matching
            // SmsTransactionProcessor.
            if (parsed.isMobileWallet && parsed.balance != null) {
                upsertWalletBalance(parsed, current, rowId)
            }
            return
        }

        val card = if (parsed.isFromCard) {
            cardRepository.cardForSms(
                bankName = parsed.bankName,
                cardLast4 = accountLast4,
                // The SMS's own type, like live SMS: a rule's type change is not the card's kind.
                type = input.account.type.toEntityType(),
                smsBody = parsed.smsBody,
                balance = parsed.balance,
                date = parsed.timestamp.toLocalDateTime()
            )
        } else null

        val linkedAccount = card?.takeIf { it.cardType == CardType.DEBIT }?.accountLast4
        val targetAccount = when {
            card == null                                         -> accountLast4
            card.cardType == CardType.CREDIT                     -> accountLast4
            linkedAccount != null                                -> linkedAccount
            // A rule made this a credit movement: it still reaches the account, as on live SMS.
            parsed.type.toEntityType() == TransactionType.CREDIT -> accountLast4
            else                                                 -> return
        }

        val isCreditCard = card?.cardType == CardType.CREDIT ||
            parsed.type.toEntityType() == TransactionType.CREDIT

        val existing = accountBalanceRepository.getLatestBalance(parsed.bankName, targetAccount)

        // A force resync may have wiped this account's rows; until a typed row exists
        // again, its type comes from the snapshot taken before the rebuild (#792). A
        // typed row wins, so a type the user sets while the resync runs is kept.
        // Balance math still starts from the rebuilt history (`existing`), never from
        // the pre-resync balance.
        val typed = existing?.takeIf { it.accountType != null }
            ?: scanContext.accountsBeforeRebuild[parsed.bankName to targetAccount]
            ?: existing
        val resolvedIsCreditCard = BalanceCalculator.resolvedIsCreditCard(isCreditCard, typed)

        // A debit-style SMS on a credit card states what is available, not owed (#1697).
        // `input.account` keeps the parser's own type; `parsed` carries the saved one.
        val statedBalance = BalanceCalculator.statedBalanceOf(
            parsed.balance, input.account.type.toEntityType(), parsed.creditLimit != null, resolvedIsCreditCard
        )
        if (statedBalance == null && parsed.balance != null && rowId != -1L) {
            transactionRepository.clearBalanceAfter(rowId)
        }

        // The save released the lock before this write. A card switched to Credit
        // in between replayed this transaction into its new account already.
        if (rowId != -1L &&
            accountBalanceRepository.hasBalanceForTransaction(parsed.bankName, targetAccount, rowId)
        ) {
            return
        }

        // The account keeps its own currency; a foreign-currency spend isn't
        // added to it (see BalanceCalculator.balanceAfter).
        val accountCurrency = existing?.currency
            ?: parsed.accountCurrency
            ?: parsed.currency
        // Moves from the balance just before this SMS in time, not the newest
        // row: the scan's parallel parsers save out of order (#982).
        val saved = accountBalanceRepository.insertSmsTransactionBalance(
            parsed.bankName, targetAccount, current.dateTime, scanContext.rebuildStartedAt
        ) { before ->
            val newBalance = BalanceCalculator.balanceAfter(
                explicitBalance = statedBalance,
                // A loan account's balance is owed too: a payment lowers it (#792).
                isCreditCard = resolvedIsCreditCard || typed?.isLoan == true,
                transactionType = BalanceCalculator.ownLegType(
                    parsed.type.toEntityType(), current, parsed.bankName, targetAccount
                ),
                transactionAmount = parsed.amount,
                transactionCurrency = parsed.currency,
                accountCurrency = accountCurrency,
                currentBalance = before
            )

            // Credit-card SMS report the AVAILABLE limit, not the total. The UI derives
            // available = creditLimit − balance, so store total = available + outstanding
            // (the post-transaction balance). Falls back to the existing stored limit when
            // the SMS carries no limit. (#486)
            val resolvedCreditLimit = if (resolvedIsCreditCard && parsed.creditLimit != null) {
                parsed.creditLimit!! + newBalance
            } else {
                existing?.creditLimit
            }

            AccountBalanceEntity(
                bankName      = parsed.bankName,
                accountLast4  = targetAccount,
                balance       = newBalance,
                timestamp     = current.dateTime,
                transactionId = if (rowId != -1L) rowId else null,
                creditLimit   = resolvedCreditLimit,
                isCreditCard  = resolvedIsCreditCard,
                smsSource     = parsed.smsBody.take(500),
                sourceType    = "TRANSACTION",
                accountType   = BalanceCalculator.preservedAccountType(typed),
                currency      = accountCurrency,
                profileId     = existing?.profileId ?: ProfileEntity.PERSONAL_ID,
                alias         = existing?.alias,
                lowBalanceThreshold = existing?.lowBalanceThreshold
            ).withAccountFieldsOf(existing)
        }

        val logMsg = if (parsed.creditLimit != null) {
            "Saved balance/limit (${CurrencyFormatter.formatCurrency(parsed.creditLimit!!, parsed.currency, maskIfHidden = false)})"
        } else {
            "Saved balance (${CurrencyFormatter.formatCurrency(saved.balance, saved.currency, maskIfHidden = false)})"
        }
        Log.i(TAG, logMsg)
    }

    /**
     * Derives a single service-level account row for a mobile-money wallet
     * (eMola, M-Pesa Mozambique). No per-account number, never a card/credit —
     * keyed on bankName + [AccountBalanceEntity.WALLET_ACCOUNT_MARKER], balance
     * taken straight from the SMS. Mirrors SmsTransactionProcessor.upsertWalletBalance.
     */
    private suspend fun upsertWalletBalance(
        parsed: ParsedTransaction,
        entity: com.pennywiseai.tracker.data.database.entity.TransactionEntity,
        rowId: Long
    ) {
        val balance = parsed.balance ?: return
        if (accountBalanceRepository.manualAccountRejectsSmsBalance(
                parsed.bankName, AccountBalanceEntity.WALLET_ACCOUNT_MARKER, parsed.accountCurrency ?: parsed.currency
            )
        ) return
        val existing = accountBalanceRepository.getLatestBalance(
            parsed.bankName,
            AccountBalanceEntity.WALLET_ACCOUNT_MARKER
        )
        val balanceEntity = AccountBalanceEntity(
            bankName      = parsed.bankName,
            accountLast4  = AccountBalanceEntity.WALLET_ACCOUNT_MARKER,
            balance       = balance,
            timestamp     = entity.dateTime,
            transactionId = if (rowId != -1L) rowId else null,
            creditLimit   = null,
            isCreditCard  = false,
            smsSource     = parsed.smsBody.take(500),
            sourceType    = "TRANSACTION",
            accountType   = BalanceCalculator.preservedAccountType(existing),
            // The balance is in the account's currency, which can differ from the spend's.
            currency      = parsed.accountCurrency ?: parsed.currency,
            profileId     = existing?.profileId ?: ProfileEntity.PERSONAL_ID,
            alias         = existing?.alias,
            lowBalanceThreshold = existing?.lowBalanceThreshold
        ).withAccountFieldsOf(existing)
        accountBalanceRepository.insertBalance(balanceEntity)
        // A wallet the user also keeps by hand follows what its SMS states.
        accountBalanceRepository.anchorManualBalanceToSms(
            parsed.bankName, AccountBalanceEntity.WALLET_ACCOUNT_MARKER, balance, balanceEntity.currency, entity.dateTime
        )
        Log.i(TAG, "Saved wallet balance for ${parsed.bankName}")
    }

    // ─── Unrecognized SMS batch ────────────────────────────────────────────────

    /** Files [batch] under Unrecognized SMS and empties it; returns how many couldn't be stored. */
    suspend fun flushUnrecognizedBatch(batch: ArrayList<ScannedSms>, isTaught: (ScannedSms) -> Boolean): Int {
        fun ScannedSms.toRow() = UnrecognizedSmsEntity(
            sender     = sender,
            smsBody    = body,
            receivedAt = timestamp.toLocalDateTime()
        )
        val (taught, others) = batch.partition(isTaught)
        batch.clear()
        var failed = 0
        try {
            unrecognizedSmsRepository.insertAll(others.map { it.toRow() })
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "Error storing unrecognized SMS batch: ${e.message}")
            failed += others.size
        }
        // A taught sender's text can repeat: the same words later are another payment, offered
        // again unless that very SMS is already booked, as on every rescan after confirming it.
        taught.forEach { sms ->
            try {
                val booked = transactionRepository.getAnyBySmsAround(
                    sms.body, sms.sender, sms.timestamp.toLocalDateTime(), UnrecognizedSmsRepository.REDELIVERY_WINDOW
                )
                if (booked == null) unrecognizedSmsRepository.insertOrRevive(sms.toRow())
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.e(TAG, "Error storing a taught unrecognized SMS: ${e.message}")
                failed++
            }
        }
        return failed
    }
}

/** What a row did to its own account for SmsTransferLinker to settle it: money in or out. */
private val MOVES_ITS_ACCOUNT = setOf(TransactionType.INCOME, TransactionType.EXPENSE)
