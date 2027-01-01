package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.dao.RefundLinkDao
import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.dao.TransactionSplitDao
import com.pennywiseai.tracker.data.database.dao.deleteRebuildableSmsTransactions
import com.pennywiseai.tracker.data.database.entity.LinkedTransaction
import com.pennywiseai.tracker.data.database.entity.ReimbursementStatus
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionWithSplits
import com.pennywiseai.tracker.data.database.entity.currentNameFor
import com.pennywiseai.tracker.data.database.rules.ENTERED_PAIR_PREFIX
import com.pennywiseai.tracker.data.database.rules.MerchantSuggestion
import com.pennywiseai.tracker.data.database.rules.MerchantSuggestions
import com.pennywiseai.tracker.data.database.rules.MoneyBack
import com.pennywiseai.tracker.data.database.rules.isPairedTransferLeg
import com.pennywiseai.tracker.data.database.rules.ledgerType
import com.pennywiseai.tracker.data.database.rules.unpairLegs
import com.pennywiseai.tracker.data.manager.TransactionDeduplication
import com.pennywiseai.tracker.data.notification.BankNotificationConfig
import com.pennywiseai.tracker.data.preferences.BudgetPreferences
import com.pennywiseai.tracker.data.statement.isStatementSender
import com.pennywiseai.tracker.data.trip.withTripGroup
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

@Singleton
open class TransactionRepository @Inject constructor(
    private val transactionDao: TransactionDao,
    private val transactionSplitDao: TransactionSplitDao,
    private val userPreferencesRepository: BudgetPreferences,
    private val categoryDao: com.pennywiseai.tracker.data.database.dao.CategoryDao,
    private val goalRepository: GoalRepository,
    private val refundLinkDao: RefundLinkDao
) {
    /** Transactions read from bank alert emails, for the email status in Settings. */
    fun observeEmailTransactionCount(): Flow<Int> =
        transactionDao.observeCountFromSendersOrAddresses(com.pennywiseai.tracker.data.email.BankEmailSenders.aliases)

    suspend fun getWebhookChanges(start: LocalDateTime, end: LocalDateTime, currency: String, profileId: String) =
        transactionDao.getWebhookChanges(start, end, currency, profileId)

    suspend fun getWebhookCurrencyRemovals(currency: String, profileId: String) =
        transactionDao.getWebhookCurrencyRemovals(currency, profileId)

    fun getWebhookTransactions(start: LocalDateTime, end: LocalDateTime, currency: String) =
        transactionDao.getTransactionsFiltered(start, end, currency, null)

    fun getAllTransactions(): Flow<List<TransactionEntity>> =
        transactionDao.getAllTransactions()

    open fun observeTransaction(id: Long): Flow<TransactionEntity?> =
        transactionDao.observeTransaction(id)

    open suspend fun getTransactionById(id: Long): TransactionEntity? =
        transactionDao.getTransactionById(id)

    suspend fun getTransactionsByIds(ids: List<Long>): List<TransactionEntity> =
        if (ids.isEmpty()) emptyList() else transactionDao.getTransactionsByIds(ids)

    /** The other, live leg of a marked transfer pair; null for any other row. */
    open suspend fun getPairPartner(txn: TransactionEntity): TransactionEntity? =
        txn.transferPairId?.let { transactionDao.getLivePairPartner(it, txn.id) }

    /**
     * The other row of a transfer entered by hand between two currencies, in the trash like [txn] or
     * live like it; null for any other row. A merged backup can bring a deleted transfer back beside
     * its trashed rows, under the same pair id: rows saved together have neighbouring ids.
     */
    open suspend fun getRowEnteredWith(txn: TransactionEntity): TransactionEntity? =
        txn.transferPairId?.takeIf { it.startsWith(ENTERED_PAIR_PREFIX) }
            ?.let { pair ->
                transactionDao.getPairLegs(pair)
                    .filter { it.isDeleted == txn.isDeleted && (it.accountNumber != txn.accountNumber || it.bankName != txn.bankName) }
                    // The paying row is always saved first, so its other half is the next id up.
                    .minWithOrNull(compareBy({ (it.id > txn.id) != (txn.ledgerType() == TransactionType.EXPENSE) }, { abs(it.id - txn.id) }))
            }

    fun getTransactionsBetweenDates(
        startDate: LocalDateTime,
        endDate: LocalDateTime
    ): Flow<List<TransactionEntity>> =
        transactionDao.getTransactionsBetweenDates(startDate, endDate)

    fun getTransactionsBetweenDates(
        startDate: LocalDate,
        endDate: LocalDate
    ): Flow<List<TransactionEntity>> =
        transactionDao.getTransactionsBetweenDates(
            startDate.atStartOfDay(),
            endDate.atTime(23, 59, 59)
        )

    fun getAllCurrencies(): Flow<List<String>> =
        transactionDao.getAllCurrencies()

    fun getCurrenciesForPeriod(startDate: LocalDateTime, endDate: LocalDateTime): Flow<List<String>> =
        transactionDao.getCurrenciesForPeriod(startDate, endDate)

    /**
     * Every category in use, most-used first. Unlimited on purpose: callers
     * filter by transaction type, and a limit applied first could leave only
     * the other type's categories (#968).
     */
    suspend fun getCategoriesByUsage(): List<String> = transactionDao.getCategoriesByUsage()

    /** Category names by use in the last 90 days, most first — the pickers' "Most used" (#1058). */
    fun observeRecentCategoryUsage(): Flow<List<String>> =
        transactionDao.observeCategoriesByUsageSince(LocalDateTime.now().minusDays(90))

    /** Past merchant names in [profileId] (null for all profiles), as [suggestMerchants] scopes them. */
    suspend fun getMerchantsInProfile(profileId: Long?): List<String> = transactionDao.getMerchantsInProfile(profileId)

    /**
     * Up to [MerchantSuggestions.LIMIT] past merchants for a merchant field showing [typed],
     * from [profileId] (null for all profiles); none for a blank field.
     */
    suspend fun suggestMerchants(typed: String, profileId: Long?): List<MerchantSuggestion> {
        if (typed.isBlank()) return emptyList()
        // One spare: the name already typed is dropped from what's shown.
        val found = transactionDao.suggestMerchants(MerchantSuggestions.likeTerm(typed), profileId, MerchantSuggestions.LIMIT + 1)
        return MerchantSuggestions.shown(found, typed)
    }

    /**
     * The one place a new row is saved for SMS, notifications, imports and chat adds, so a
     * running trip (#1463) claims it here. [joinTrip] is false for reconciling entries.
     */
    suspend fun insertTransaction(transaction: TransactionEntity, joinTrip: Boolean = true): Long {
        val named = withCurrentCategoryNames(listOf(transaction))
        val row = (if (joinTrip) transactionDao.withTripGroup(named) else named).single()
        // The trip may have been deleted since the lookup; the row must not be saved pointing at nothing.
        return transactionDao.insertClearingDanglingGroup(row)
    }

    /** Each row's id, in order; -1 for a row the database ignored (its hash is already there). */
    suspend fun insertTransactions(transactions: List<TransactionEntity>): List<Long> {
        val rows = transactionDao.withTripGroup(withCurrentCategoryNames(transactions))
        return transactionDao.insertAllClearingDanglingGroups(rows)
    }

    /**
     * Auto-categorization speaks in built-in names ("Food & Dining"); if the user
     * renamed that category (#823), new rows get its current name instead.
     */
    private suspend fun withCurrentCategoryNames(transactions: List<TransactionEntity>): List<TransactionEntity> {
        val categories = categoryDao.getAllCategoriesList()
        if (categories.none { it.systemName != null && it.systemName != it.name }) return transactions
        return transactions.map { tx ->
            tx.copy(
                category = categories.currentNameFor(tx.category),
                budgetCategory = tx.budgetCategory?.let { categories.currentNameFor(it) }
            )
        }
    }

    /**
     * Every edit goes through here, so a lowered amount also caps the goal
     * contributions taken from this transaction (#914).
     */
    suspend fun updateTransaction(transaction: TransactionEntity) = goalRepository.writeAndCap(transaction.id) {
        writeKeepingSplit(transaction)
    }

    /**
     * Undo of a transfer pair: writes [transaction] back with the reimbursement (#1389) that
     * becoming a transfer cleared, in one database transaction so neither lands alone.
     */
    suspend fun restoreTransaction(transaction: TransactionEntity, reimbursement: ReimbursementStatus?, reimbursedById: Long?) =
        goalRepository.writeAndCap(transaction.id) {
            writeKeepingSplit(transaction)
            if (reimbursement != null) setReimbursement(transaction.id, reimbursement, reimbursedById)
        }

    /**
     * Marks a debit and its credit as one transfer (#385): both rows turn TRANSFER with the
     * same from/to and a shared [TransactionEntity.transferPairId], so each stays one leg.
     * Balances stay untouched: the money moved when the two SMS arrived. Refused (false,
     * nothing written) while either row has money back linked (#1525): becoming a transfer
     * would drop those links, and Undo restores only the rows.
     */
    // ponytail: NonCancellable covers leaving the screen mid-write, not a crash between the
    // two writes; move both into one database transaction if that ever shows up.
    suspend fun markAsTransferPair(expense: TransactionEntity, income: TransactionEntity): Boolean = withContext(NonCancellable) {
        if (refundLinkDao.hasLiveLinks(expense.id) || refundLinkDao.hasLiveLinks(income.id)) return@withContext false
        val now = LocalDateTime.now()
        val pairId = java.util.UUID.randomUUID().toString()
        listOf(expense, income).forEach { row ->
            updateTransaction(
                row.copy(
                    transactionType = TransactionType.TRANSFER,
                    fromAccount = expense.accountNumber,
                    toAccount = income.accountNumber,
                    fromBankName = expense.bankName,
                    toBankName = income.bankName,
                    transferPairId = pairId,
                    updatedAt = now
                )
            )
        }
        true
    }

    /**
     * "Not a transfer" (#801): turns both rows of a marked pair back into the expense and
     * the income they were. Balances stay untouched, as in [markAsTransferPair]. False, with
     * nothing written, when [transactionId] isn't in a pair or a row's side can't be told.
     * One database transaction holds the reads and both writes, so it never leaves half a
     * pair or undoes an edit made meanwhile.
     */
    suspend fun unmarkTransferPair(transactionId: Long): Boolean = goalRepository.writeAndCap(transactionId) {
        val unpaired = transactionDao.getTransactionById(transactionId)?.let { unpairedRows(it) } ?: return@writeAndCap false
        unpaired.forEach { updateTransaction(it) }
        true
    }

    /** Whether [unmarkTransferPair] would work on [transaction]: its side may only be known from the other row. */
    suspend fun canUnmarkTransferPair(transaction: TransactionEntity): Boolean = unpairedRows(transaction) != null

    private suspend fun unpairedRows(transaction: TransactionEntity): List<TransactionEntity>? =
        // One entered as a transfer between two currencies was never two payments.
        transaction.takeIf { it.isPairedTransferLeg }?.transferPairId?.takeUnless { it.startsWith(ENTERED_PAIR_PREFIX) }?.let { unpairLegs(transactionDao.getPairLegs(it)) }

    /** Ids of every row with money back linked to a live row (#1525), as [RefundLinkDao.hasLiveLinks] counts them. */
    suspend fun getMoneyBackLinkedIds(): Set<Long> = refundLinkDao.getLiveLinkedIds().toHashSet()

    /**
     * Which sides of [transactionId] have money back linked to a live row (#1525). A link to
     * a row in the trash doesn't block an edit; restoring that row drops it if it no longer fits.
     */
    suspend fun moneyBackLinkSides(transactionId: Long): com.pennywiseai.tracker.data.database.rules.MoneyBack.LinkSides =
        com.pennywiseai.tracker.data.database.rules.MoneyBack.LinkSides(
            asPurchase = refundLinkDao.hasLiveLinksAsPurchase(transactionId),
            asRefund = refundLinkDao.hasLiveLinksAsRefund(transactionId)
        )

    /**
     * Writes [transaction] so a split bill (#346) survives a stale copy of the
     * row: whether it's split comes from its loan_shares rows, not the stored
     * total; it stays an expense in its currency, at least its shares; and
     * `lent_shares_total` is written from those same rows. Its reimbursement
     * (#1389) survives too: see [keepReimbursement]. Money back (#1525) keeps the
     * stored totals, which only its links write; a link the new row can't hold
     * any more is dropped ([RefundLinkDao.dropBrokenLinks]).
     */
    private suspend fun writeKeepingSplit(transaction: TransactionEntity) {
        val amounts = transactionDao.getShareAmounts(transaction.id)
        val shares = if (amounts.isEmpty()) null else amounts.fold(java.math.BigDecimal.ZERO, java.math.BigDecimal::add)
        val persisted = transactionDao.getTransactionById(transaction.id)
        val safe = com.pennywiseai.tracker.domain.loan.SplitRules.keepSplitBill(persisted.takeIf { shares != null }, transaction, shares)
        transactionDao.updateTransaction(
            keepReimbursement(persisted, safe).copy(
                lentSharesTotal = shares,
                refundedTotal = persisted?.refundedTotal,
                refundLinkedTotal = persisted?.refundLinkedTotal,
                updatedAt = LocalDateTime.now()
            )
        )
        // Its type or destination may have changed: a transfer into a Loan account is spending (#1830).
        transactionDao.refreshCountsAsSpending(listOf(transaction.id))
        // Links, not totals: the totals skip links to deleted rows, which still count once restored.
        if (refundLinkDao.hasLinks(transaction.id)) {
            refundLinkDao.dropBrokenLinks(transaction.id)
            refundLinkDao.syncWithCounterparts(transaction.id)
        }
    }

    open suspend fun deleteTransaction(transaction: TransactionEntity, hardDelete: Boolean = false) {
        if (hardDelete) {
            hardDeletingLinked(transaction.id) { transactionDao.deleteTransaction(transaction) }
        } else {
            transactionDao.softDeleteTransaction(transaction.id)
            refundLinkDao.syncWithCounterparts(transaction.id)
        }
    }

    suspend fun deleteTransactionById(id: Long, hardDelete: Boolean = false) {
        if (hardDelete) {
            hardDeletingLinked(id) { transactionDao.deleteTransactionById(id) }
        } else {
            transactionDao.softDeleteTransaction(id)
            refundLinkDao.syncWithCounterparts(id)
        }
    }

    /**
     * Runs [delete] for row [id]; its money-back links (#1525) cascade away with it, so the
     * rows they joined it to are re-synced after.
     */
    private suspend inline fun hardDeletingLinked(id: Long, delete: () -> Unit) {
        val counterparts = refundLinkDao.getCounterpartIds(id)
        delete()
        counterparts.forEach { refundLinkDao.syncRefundTotals(it) }
    }

    /** @return the number of rows actually removed. */
    suspend fun deleteAllTransactions(): Int =
        transactionDao.deleteAllTransactions()

    /** See [TransactionDao.observeAllTransactionCount]. */
    fun observeAllTransactionCount(): Flow<Int> =
        transactionDao.observeAllTransactionCount()

    /** See [TransactionDao.observeActiveTransactionCount]. */
    fun observeActiveTransactionCount(): Flow<Int> =
        transactionDao.observeActiveTransactionCount()

    /** See [TransactionDao.countAllTransactions]. */
    suspend fun countAllTransactions(): Int =
        transactionDao.countAllTransactions()

    /** See [deleteRebuildableSmsTransactions]; run inside one database transaction. */
    suspend fun deleteRebuildableSmsTransactions(from: LocalDateTime, inboxMessages: Map<Pair<String, String>, Int>): Set<Pair<String, String>> =
        transactionDao.deleteRebuildableSmsTransactions(
            BankNotificationConfig.notificationAliases.toList(),
            from,
            inboxMessages
        )

    /** See [TransactionDao.getTransactionByAmountAndDateIncludingDeleted]. */
    suspend fun getTransactionByAmountAndDateIncludingDeleted(
        amount: BigDecimal,
        dateStart: LocalDateTime,
        dateEnd: LocalDateTime
    ): List<TransactionEntity> =
        transactionDao.getTransactionByAmountAndDateIncludingDeleted(amount, dateStart, dateEnd)

    // Helper method to check if transaction exists by hash
    suspend fun getTransactionByHash(transactionHash: String): TransactionEntity? =
        transactionDao.getTransactionByHash(transactionHash)

    /** See [TransactionDao.getAnyBySms]. */
    suspend fun getAnyBySms(smsBody: String, smsSender: String?): TransactionEntity? =
        transactionDao.getAnyBySms(smsBody, smsSender)

    /** See [TransactionDao.getAnyBySmsBetween]. */
    suspend fun getAnyBySmsAround(smsBody: String, smsSender: String?, time: LocalDateTime, window: java.time.Duration): TransactionEntity? =
        transactionDao.getAnyBySmsBetween(smsBody, smsSender, time.minus(window), time.plus(window))

    /** Drops a stated balance that isn't the account's figure (see BalanceCalculator.statedBalanceOf). */
    suspend fun clearBalanceAfter(id: Long) = transactionDao.clearBalanceAfter(id)

    /** See [TransactionDao.getActiveSmsDuplicateRows]. */
    suspend fun getActiveSmsDuplicateRows(): List<TransactionEntity> =
        transactionDao.getActiveSmsDuplicateRows()

    /**
     * Rewrites a stored row's amount and currency with a fresh read of the same
     * SMS — only for amounts [TransactionDeduplication.isParseArtifact] proves
     * were an older parser's mistake. Only those two columns change, and only if
     * the row still holds the bad amount, so nothing the user saved is lost.
     *
     * Left for the user to review instead:
     *  - split transactions — the splits were sized to the old amount
     *  - a loan-linked row whose currency would change — loan totals sum their
     *    linked rows as one currency (the manual edit path forbids this too)
     *
     * The hash is left alone (it's unique; a soft-deleted duplicate may hold the
     * new one), and account balances aren't shifted: these are historical rows,
     * since re-anchored by the bank's own figures, so a delta now would
     * double-count.
     *
     * @return whether the row was repaired.
     */
    suspend fun correctParsedAmount(stored: TransactionEntity, fresh: TransactionEntity): Boolean =
        // The split, loan and goal guards live in the UPDATE itself, so they see
        // the row as it is at write time, not as it was when [stored] was read.
        goalRepository.writeAndCap(stored.id) {
            transactionDao.repairParsedAmount(
                id = stored.id,
                amount = fresh.amount,
                currency = fresh.currency,
                now = LocalDateTime.now(),
                expectedAmount = stored.amount,
                expectedCurrency = stored.currency
            ) > 0
        }

    /**
     * The subset of [hashes] already present. Chunked under SQLite's 999
     * bind-variable limit (Room does not auto-chunk `IN (:list)`), so a large
     * CSV import can't crash with "too many SQL variables".
     */
    suspend fun getBanksByHash(hashes: List<String>): Map<String, String?> =
        hashes.chunked(900).flatMap { transactionDao.getExistingHashes(it) }.associate { it.hash to it.bankName }

    /**
     * The import content key ([com.pennywiseai.tracker.data.csv.CsvTransactionImporter.contentKey])
     * of every entry dated from [from] to [to], once per entry, deleted ones too (as
     * [getBanksByHash] counts them: an import doesn't bring back what the user deleted).
     */
    suspend fun getImportMatchKeys(from: LocalDateTime, to: LocalDateTime): List<String> =
        // date_time compares as text: ask a day wider on each side; the key holds the exact second.
        transactionDao.getImportMatchRows(from.minusDays(1), to.plusDays(1)).map {
            com.pennywiseai.tracker.data.csv.CsvTransactionImporter.contentKey(
                it.dateTime, it.merchantName, it.amount, it.transactionType, it.currency, it.bankName, it.accountNumber
            )
        }

    /** See [TransactionDao.findRecentExpensesByMerchant]. */
    suspend fun findRecentExpensesByMerchant(
        merchant: String,
        currency: String,
        since: java.time.LocalDateTime,
    ): List<TransactionEntity> =
        transactionDao.findRecentExpensesByMerchant(merchant, currency, since)

    /** Transactions (deleted included) with any of [hashes], in chunks under SQLite's bound-variable limit. */
    suspend fun getTransactionsByHashes(hashes: List<String>): List<TransactionEntity> =
        hashes.chunked(500).flatMap { transactionDao.getTransactionsByHashes(it) }

    suspend fun getTransactionsBetweenDatesList(startDate: LocalDateTime, endDate: LocalDateTime): List<TransactionEntity> =
        transactionDao.getTransactionsBetweenDatesList(startDate, endDate)

    open suspend fun getAccountBalanceWindow(
        startDate: LocalDateTime,
        endDate: LocalDateTime,
        currency: String,
        bank: String,
        last4: String
    ): List<TransactionEntity> = transactionDao.getAccountBalanceWindow(startDate, endDate, currency, bank, last4)

    suspend fun getOldestTransactionDateTime(): LocalDateTime? = transactionDao.getOldestTransactionDateTime()

    suspend fun findPotentialDuplicates(transaction: TransactionEntity): List<TransactionEntity> {
        if (!TransactionDeduplication.hasUpiReference(transaction)) return emptyList()

        return transactionDao.findPotentialDuplicatesByReference(
            reference = transaction.reference.orEmpty(),
            amount = transaction.amount,
            transactionType = transaction.transactionType,
            currency = transaction.currency,
            accountNumber = transaction.accountNumber,
            startDate = transaction.dateTime.minus(TransactionDeduplication.UPI_DUPLICATE_WINDOW),
            endDate = transaction.dateTime.plus(TransactionDeduplication.UPI_DUPLICATE_WINDOW)
        ).filter { candidate ->
            candidate.id != transaction.id &&
                TransactionDeduplication.isSameUpiTransaction(candidate, transaction)
        }
    }

    suspend fun getTransactionByAmountAndDate(
        amount: BigDecimal,
        dateStart: LocalDateTime,
        dateEnd: LocalDateTime
    ): List<TransactionEntity> =
        transactionDao.getTransactionByAmountAndDate(amount, dateStart, dateEnd)

    /**
     * A transaction a bank SMS or notification recorded on [day] that one of [amount] entered by hand
     * may repeat: same currency, money moving the same way. A transfer can match either way, as the
     * bank writes each side as a plain debit or credit.
     */
    suspend fun recordedFromMessage(amount: BigDecimal, currency: String, type: TransactionType, day: LocalDate): TransactionEntity? =
        getTransactionByAmountAndDate(amount, day.atStartOfDay(), day.atTime(LocalTime.MAX)).filter {
            // An imported statement's rows keep their text as smsBody too.
            it.smsBody != null && !isStatementSender(it.smsSender.orEmpty()) && it.currency == currency &&
                (type == TransactionType.TRANSFER || it.ledgerType() == TransactionType.TRANSFER ||
                    (it.ledgerType() == TransactionType.INCOME) == (type == TransactionType.INCOME))
        }.maxByOrNull { it.dateTime }

    /** Duplicate id → the id of the row that stays. */
    suspend fun findGPayDuplicatesForCleanup(): Map<Long, Long> {
        val candidates = transactionDao.findPotentialDuplicatesByReference()
        return TransactionDeduplication.duplicatesToKeepers(candidates)
    }

    /**
     * Soft-deletes an automatically found duplicate, first moving any goal
     * contributions on it to [keeperId] so they aren't lost with it (#914).
     * A duplicate whose split shares (#346) can't move to [keeperId] is kept:
     * deleting it would hide the bill those debts came from. So is one whose shares or goal
     * contributions would land on a keeper with money back linked (#1525): a linked row can
     * hold neither, so the user unlinks first. The same holds the other way: a duplicate with
     * money back linked is kept when the keeper has goal contributions, split shares or a loan, which
     * would make [RefundLinkDao.moveLinksToKeeper] drop its links. All of it is one database
     * transaction: the money-back totals are a cache nothing rebuilds, so they can't be left
     * half moved.
     * @return whether the duplicate was deleted.
     */
    suspend fun deleteDuplicate(duplicateId: Long, keeperId: Long): Boolean = goalRepository.writeAndCap(keeperId) {
        val hasShares = transactionDao.getShareAmounts(duplicateId).isNotEmpty()
        if ((hasShares || refundLinkDao.isGoalLinked(duplicateId)) && refundLinkDao.hasLiveLinks(keeperId)) return@writeAndCap false
        if (refundLinkDao.hasLiveLinks(duplicateId) &&
            (refundLinkDao.isGoalLinked(keeperId) || transactionDao.getShareAmounts(keeperId).isNotEmpty() ||
                transactionDao.getTransactionById(keeperId)?.loanId != null)
        ) return@writeAndCap false
        if (hasShares &&
            !transactionDao.moveSharesToKeeper(duplicateId, keeperId)
        ) return@writeAndCap false
        goalRepository.moveContributions(duplicateId, keeperId)
        // Money back (#1525) goes with the keeper where it fits, re-synced once the duplicate is gone.
        refundLinkDao.moveLinksToKeeper(duplicateId, keeperId)
        transactionDao.softDeleteDuplicate(duplicateId, keeperId)
        refundLinkDao.syncWithCounterparts(keeperId)
        true
    }

    /** Restores a deleted row from its snapshot, through the split-bill guard (#346). */
    open suspend fun undoDeleteTransaction(transaction: TransactionEntity) {
        writeKeepingSplit(transaction.copy(isDeleted = false))
        // Its money back (#1525) counts again.
        refundLinkDao.syncWithCounterparts(transaction.id)
    }

    // ── Money back (#1525) ──

    /** The live incoming rows that paid [purchaseId] back, each with its linked amount. */
    fun observeMoneyBackOf(purchaseId: Long): Flow<List<LinkedTransaction>> = refundLinkDao.observeRefundsOf(purchaseId)

    /** The live purchases [refundId] paid back, each with its linked amount. */
    fun observeMoneyBackFor(refundId: Long): Flow<List<LinkedTransaction>> = refundLinkDao.observePurchasesOf(refundId)

    /** Whether [purchase] can take money back at all (see [RefundLinkDao.canTakeMoneyBack]). */
    suspend fun canTakeMoneyBack(purchase: TransactionEntity): Boolean = refundLinkDao.canTakeMoneyBack(purchase)

    /**
     * Incoming rows that could pay [purchase] back: same currency, from the purchase's day
     * on, not linked to it yet and with something still free, newest first.
     */
    suspend fun getMoneyBackCandidates(purchase: TransactionEntity): List<TransactionEntity> {
        val dayStart = purchase.dateTime.toLocalDate().atStartOfDay()
        // date_time compares as text, and "2026-11-01 08:30:00" sorts before "2026-11-01T00:00:00":
        // ask SQL from a day earlier and keep the purchase's day on by the parsed date.
        return refundLinkDao.getRefundCandidates(purchase.id, purchase.currency, dayStart.minusDays(1))
            .filter { !it.dateTime.isBefore(dayStart) && com.pennywiseai.tracker.data.database.rules.MoneyBack.freeOn(it).signum() > 0 }
    }

    /**
     * Links [refundIds] to [purchaseId] in the order given, each taking what it can of what
     * is left ([RefundLinkDao.link]). Returns the links made, as (refund id, amount).
     */
    suspend fun linkMoneyBack(purchaseId: Long, refundIds: List<Long>): List<Pair<Long, BigDecimal>> =
        refundLinkDao.link(purchaseId, refundIds.map { it to null })

    suspend fun unlinkMoneyBack(purchaseId: Long, refundId: Long) = refundLinkDao.unlink(purchaseId, refundId)

    /** Whether [refund] can pay purchases back at all (see [RefundLinkDao.canPayMoneyBack]). */
    suspend fun canPayMoneyBack(refund: TransactionEntity): Boolean = refundLinkDao.canPayMoneyBack(refund)

    /**
     * Purchases [refund] could have paid back: same currency, up to the payment's day, not
     * linked to it yet and with something still to come back. Those waiting to be paid back
     * from any day come first; the others from the last [MoneyBack.PURCHASE_WINDOW_DAYS] days,
     * newest first. Card purchases only with [includeCredit]; whether each of the rest counts
     * in any total (an ignored account) is the caller's to check.
     */
    suspend fun getPurchasesPaidBackCandidates(refund: TransactionEntity, includeCredit: Boolean): List<TransactionEntity> {
        val nextDay = refund.dateTime.toLocalDate().plusDays(1).atStartOfDay()
        val windowStart = nextDay.minusDays(MoneyBack.PURCHASE_WINDOW_DAYS + 1)
        // date_time compares as text (see getMoneyBackCandidates): ask SQL a day wider on each side
        // and keep the window by the parsed date.
        return refundLinkDao.getPurchaseCandidates(
            refundId = refund.id,
            currency = refund.currency,
            since = windowStart.minusDays(1),
            until = nextDay.plusDays(1),
            includeCredit = includeCredit,
            limit = MoneyBack.PURCHASE_CANDIDATE_LIMIT,
        ).filter {
            it.dateTime.isBefore(nextDay) &&
                (it.reimbursementStatus == ReimbursementStatus.PENDING || !it.dateTime.isBefore(windowStart)) &&
                MoneyBack.leftOn(it).signum() > 0
        }
    }

    /**
     * Links [refundId] to [purchaseIds] in the order given, each taking what it can of what is
     * free on the payment ([RefundLinkDao.linkPurchases]). Returns the links made, as
     * (purchase id, amount).
     */
    suspend fun linkPurchasesPaidBack(refundId: Long, purchaseIds: List<Long>): List<Pair<Long, BigDecimal>> =
        refundLinkDao.linkPurchases(refundId, purchaseIds)

    /** See [TransactionDao.updateCategoryForMerchant]. */
    suspend fun updateCategoryForMerchant(merchantName: String, types: Collection<TransactionType>, excludeId: Long, newCategory: String): Int =
        transactionDao.updateCategoryForMerchant(merchantName, types.map { it.name }, excludeId, newCategory)

    suspend fun updateCategory(transactionId: Long, category: String) {
        transactionDao.updateCategoryById(transactionId, category, LocalDateTime.now())
    }

    /**
     * Counts the row out of (or back into) totals. Only the flag is written: a
     * whole-row update from a stale copy could undo a category learned meanwhile.
     * Returns the rows changed (0 when it already had that value).
     */
    suspend fun setExcludedFromAnalytics(transactionId: Long, excluded: Boolean): Int =
        transactionDao.setExcludedFromAnalytics(transactionId, excluded, LocalDateTime.now())

    /** Whether budgets for all spending count this card bill payment (#1888). */
    suspend fun setCountsCardBill(transactionId: Long, counts: Boolean) =
        transactionDao.setCountsCardBill(transactionId, counts, LocalDateTime.now())

    /**
     * Marks the row reimbursable ([ReimbursementStatus.PENDING]), reimbursed (optionally by
     * the incoming payment [reimbursedById]) or, with null, not reimbursable (#1389). Only
     * these columns are written, like [setExcludedFromAnalytics]. A link without
     * REIMBURSED is dropped.
     */
    suspend fun setReimbursement(transactionId: Long, status: ReimbursementStatus?, reimbursedById: Long? = null): Int =
        transactionDao.setReimbursement(
            transactionId,
            status?.name,
            reimbursedById.takeIf { status == ReimbursementStatus.REIMBURSED && it != transactionId },
            LocalDateTime.now()
        )

    fun observeReimbursables(): Flow<List<TransactionEntity>> = transactionDao.observeReimbursables()

    fun observeReimbursedBy(paymentId: Long): Flow<List<TransactionEntity>> = transactionDao.observeReimbursedBy(paymentId)

    fun observeReimbursementPayment(paymentId: Long): Flow<TransactionEntity?> = transactionDao.observeReimbursementPayment(paymentId)

    /** See [TransactionDao.getMovableMerchantRowIds]. */
    suspend fun getMovableMerchantRowIds(merchantName: String, category: String, types: Collection<TransactionType>): List<Long> =
        transactionDao.getMovableMerchantRowIds(merchantName, category, types.map { it.name })

    /** The rows with [ids], in chunks under SQLite's variable limit. */
    suspend fun getByIds(ids: List<Long>): List<TransactionEntity> = ids.chunked(500).flatMap { transactionDao.getTransactionsByIds(it) }

    /** Moves the rows of [ids] still in [from] to [to], in chunks under SQLite's variable limit; returns the count. */
    suspend fun moveCategory(ids: List<Long>, from: String, to: String): Int =
        ids.chunked(500).sumOf { transactionDao.moveCategory(it, from, to) }

    /** How many rows [updateCategoryForMerchant] would move. */
    suspend fun countRecategorizableForMerchant(merchantName: String, types: Collection<TransactionType>, excludeId: Long): Int =
        transactionDao.countRecategorizableForMerchant(merchantName, types.map { it.name }, excludeId)

    suspend fun countExplicitProfileMismatchForAccount(
        bankName: String,
        accountLast4: String,
        profileId: Long
    ): Int {
        return transactionDao.countExplicitProfileMismatchForAccount(bankName, accountLast4, profileId)
    }

    suspend fun setProfileForAccountTransactions(
        bankName: String,
        accountLast4: String,
        profileId: Long
    ): Int {
        return transactionDao.setProfileForAccountTransactions(
            bankName,
            accountLast4,
            profileId,
            LocalDateTime.now()
        )
    }

    // Additional methods for Home screen
    data class MonthlyBreakdown(
        val total: BigDecimal,
        val income: BigDecimal,
        val expenses: BigDecimal
    )

    fun getTransactionsByAccount(bankName: String, accountLast4: String): Flow<List<TransactionEntity>> {
        return transactionDao.getTransactionsByAccount(bankName, accountLast4)
    }

    suspend fun countByAccount(bankName: String, accountLast4: String): Int =
        transactionDao.countByAccount(bankName, accountLast4)

    /**
     * Bulk re-target every transaction on the source account to the target
     * account. Used by the account-merge feature (#368). Returns the row
     * count actually updated. Caller cleans up the source account's balance
     * rows afterwards via [AccountBalanceRepository.deleteAccount].
     */
    suspend fun mergeAccountTransactions(
        sourceBankName: String,
        sourceAccountLast4: String,
        targetBankName: String,
        targetAccountLast4: String
    ): Int = transactionDao.mergeAccountTransactions(
        sourceBankName = sourceBankName,
        sourceAccountLast4 = sourceAccountLast4,
        targetBankName = targetBankName,
        targetAccountLast4 = targetAccountLast4,
        updatedAt = LocalDateTime.now()
    )

    /** Re-target TRANSFER from/to-account refs after an account merge (#368). */
    suspend fun retargetTransferLegRefs(
        sourceBankName: String,
        sourceAccountLast4: String,
        targetAccountLast4: String,
        targetBankName: String = sourceBankName
    ): Int {
        val ids = transactionDao.getAccountTransferLegRefIds(sourceBankName, sourceAccountLast4)
        return ids.chunked(500).sumOf { batch ->
            transactionDao.retargetTransferLegRefs(
                transactionIds = batch,
                sourceBankName = sourceBankName,
                targetBankName = targetBankName,
                sourceAccountLast4 = sourceAccountLast4,
                targetAccountLast4 = targetAccountLast4,
                updatedAt = LocalDateTime.now()
            )
        }.also {
            // The transfers now name the merged account, which may or may not be a Loan (#1830).
            if (ids.isNotEmpty()) transactionDao.refreshAllCountsAsSpending()
        }
    }

    // Methods for batch rule application
    suspend fun getAllTransactionsList(): List<TransactionEntity> {
        // Get all non-deleted transactions as a list (not Flow) for batch processing
        // Use a large date range to get all transactions
        val startDate = LocalDateTime.of(2000, 1, 1, 0, 0)
        val endDate = LocalDateTime.now().plusYears(10)
        return transactionDao.getTransactionsBetweenDatesList(startDate, endDate)
    }

    suspend fun getTransactionsPageAfter(after: Long, upTo: Long, limit: Int): List<TransactionEntity> =
        transactionDao.getTransactionsPageAfter(after, upTo, limit)

    suspend fun maxLiveTransactionId(): Long? = transactionDao.maxLiveTransactionId()

    suspend fun countLiveTransactions(): Int = transactionDao.countLiveTransactions()

    // ========== Transaction Split Methods ==========

    /**
     * Gets transactions with their splits for a date range and currency.
     * Useful for analytics that need to consider split amounts by category.
     */
    fun getTransactionsWithSplitsFiltered(
        startDate: LocalDate,
        endDate: LocalDate,
        currency: String
    ): Flow<List<TransactionWithSplits>> =
        transactionSplitDao.getTransactionsWithSplitsFiltered(
            startDate.atStartOfDay(),
            endDate.atTime(23, 59, 59),
            currency
        )

    /**
     * Gets transactions with their splits for a date range across all currencies.
     * Used for unified currency mode where all currencies are loaded and converted.
     */
    fun getTransactionsWithSplitsFiltered(
        startDate: LocalDate,
        endDate: LocalDate
    ): Flow<List<TransactionWithSplits>> =
        transactionSplitDao.getTransactionsWithSplitsAllCurrencies(
            startDate.atStartOfDay(),
            endDate.atTime(23, 59, 59)
        )

    /** Splits of every non-deleted transaction, observed so split edits re-emit. */
    fun observeSplitsForActiveTransactions(): Flow<List<TransactionSplitEntity>> =
        transactionSplitDao.observeSplitsForActiveTransactions()

    /** How many splits each split transaction has, by transaction id; unsplit rows are absent. */
    fun observeSplitCounts(): Flow<Map<Long, Int>> =
        observeSplitsForActiveTransactions().map { splits -> splits.groupingBy { it.transactionId }.eachCount() }

    /**
     * Gets splits for a specific transaction.
     */
    fun getSplitsForTransaction(transactionId: Long): Flow<List<TransactionSplitEntity>> =
        transactionSplitDao.getSplitsForTransaction(transactionId)

    /**
     * Checks if a transaction has splits.
     */
    suspend fun hasSplits(transactionId: Long): Boolean =
        transactionSplitDao.hasSplits(transactionId)

    /**
     * Saves splits for a transaction, replacing any existing splits.
     */
    suspend fun saveSplits(transactionId: Long, splits: List<TransactionSplitEntity>) {
        // Delete existing splits
        transactionSplitDao.deleteSplitsForTransaction(transactionId)
        // Insert new splits
        if (splits.isNotEmpty()) {
            transactionSplitDao.insertSplits(splits.map { it.copy(transactionId = transactionId) })
        }
    }

    /**
     * Removes all splits from a transaction.
     */
    suspend fun removeSplits(transactionId: Long) {
        transactionSplitDao.deleteSplitsForTransaction(transactionId)
    }

    /**
     * Inserts a single split.
     */
    suspend fun insertSplit(split: TransactionSplitEntity): Long =
        transactionSplitDao.insertSplit(split)
}

/**
 * [updated] as it may be written over [persisted] (#1389). Only [TransactionRepository.setReimbursement]
 * sets the reimbursement columns, so a full-row write keeps the stored ones: an edit opened
 * before the row was marked can't unmark it. Only money out waits to be paid back, so a row
 * retyped to anything else (income, a transfer) drops them.
 */
internal fun keepReimbursement(persisted: TransactionEntity?, updated: TransactionEntity): TransactionEntity {
    val moneyOut = updated.transactionType == TransactionType.EXPENSE || updated.transactionType == TransactionType.CREDIT
    return updated.copy(
        reimbursementStatus = persisted?.reimbursementStatus?.takeIf { moneyOut },
        reimbursedById = persisted?.reimbursedById?.takeIf { moneyOut },
    )
}
