package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.core.ApplicationScope
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.dao.AccountBalanceDao
import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.rules.isPairedTransferLeg
import com.pennywiseai.tracker.data.database.rules.ledgerType
import com.pennywiseai.tracker.data.database.rules.signedAccountSum
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.ledger.BalanceCalculator
import com.pennywiseai.tracker.data.ledger.TransferRows
import com.pennywiseai.tracker.data.ledger.isManualLedger
import com.pennywiseai.tracker.data.ledger.netTransfersInto
import com.pennywiseai.tracker.data.ledger.resolvedCurrency
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.preferences.NotificationPreferences
import com.pennywiseai.tracker.data.trip.withTripGroup
import com.pennywiseai.tracker.domain.model.AccountType
import com.pennywiseai.tracker.domain.model.buildProfileAccountKeys
import com.pennywiseai.tracker.domain.model.toDatabaseString
import com.pennywiseai.tracker.utils.CurrencyFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
open class AccountBalanceRepository @Inject constructor(
    private val accountBalanceDao: AccountBalanceDao,
    private val transactionDao: TransactionDao,
    private val database: PennyWiseDatabase,
    private val userPreferencesRepository: NotificationPreferences,
    @ApplicationScope private val scope: CoroutineScope
) {
    companion object {
        const val SOURCE_OPENING = "OPENING"
        const val SOURCE_MANUAL = "MANUAL"
        private const val WALK_PAGE = 100
    }

    private val rearmJobs = java.util.concurrent.ConcurrentHashMap.newKeySet<Job>()
    private val pendingRearm = java.util.concurrent.ConcurrentHashMap<Pair<String, String>, Job>()

    /** Runs [block] as one database transaction; the repositories it calls join it, and a throw rolls it all back. */
    suspend fun <T> inTransaction(block: suspend () -> T): T = database.withTransaction { block() }

    suspend fun insertBalance(balance: AccountBalanceEntity): Long {
        if (!(balance.isLoan || balance.isInvestment) || balance.sourceType != "MANUAL") return accountBalanceDao.insertBalance(balance)
        // A Loan or Investment account added by hand may already be named by earlier transfers (#1830).
        return database.withTransaction {
            accountBalanceDao.insertBalance(balance).also { transactionDao.refreshAllCountsAsSpending() }
        }
    }

    suspend fun getLatestBalance(bankName: String, accountLast4: String): AccountBalanceEntity? {
        return accountBalanceDao.getLatestBalance(bankName, accountLast4)
    }

    /**
     * Writes the balance row of an SMS transaction stamped [at], the one rule
     * the live receiver and the inbox scan share (#982). [build] gets the
     * balance just before [at] (the newest row at or before it, not the newest
     * row overall) and returns the row to insert. Whatever that row changed is
     * carried to the derived rows after it, up to the next anchor, so SMS
     * handled in any order end with the history that time order gives. A row
     * whose SMS stated a balance keeps that figure and rebases the derived
     * rows after it. Pass [rebuildStartedAt] while a resync puts the SMS history
     * back (see [AccountBalanceDao.getBalanceRowsAfter]). Card and loan rows shift
     * too (#1621): a later row whose SMS stated its available limit (#486) keeps
     * that available, so its limit moves with its balance; a later row whose
     * limit is the one before it (copied, or set by the user) follows that row's
     * limit instead; see [shiftDerivedRowsAfter]. Another transaction's row at [at] (a
     * transfer's leg, or a second SMS in the same second, #1545) keeps its place: the new
     * row goes to the first free millisecond after it, as the unique index would replace
     * it, and builds on the balance just before that. This transaction's own row at [at]
     * is replaced, so processing it again writes no second row. [build] may run twice, so
     * it must be pure.
     */
    suspend fun insertSmsTransactionBalance(
        bankName: String,
        accountLast4: String,
        at: LocalDateTime,
        rebuildStartedAt: LocalDateTime? = null,
        build: (before: BigDecimal?) -> AccountBalanceEntity
    ): AccountBalanceEntity = database.withTransaction {
        var before = accountBalanceDao.getBalanceAtOrBefore(bankName, accountLast4, at)
        var row = build(before?.balance)
        val txnId = row.transactionId
        fun AccountBalanceEntity.isOtherTransactions() = transactionId != null && transactionId != txnId
        var stamp = at
        val atRow = before?.takeIf { it.timestamp == at }
        if (atRow != null && atRow.isOtherTransactions()) {
            // Past it, every row not this transaction's keeps its place too.
            stamp = at.plusNanos(1_000_000)
            while (true) {
                val there = accountBalanceDao.getBalanceAtOrBefore(bankName, accountLast4, stamp)
                    ?.takeIf { it.timestamp == stamp }
                if (there == null || (txnId != null && there.transactionId == txnId)) break
                stamp = stamp.plusNanos(1_000_000)
            }
            // The newest row strictly before it: one of its own there is replaced.
            before = accountBalanceDao.getBalanceAtOrBefore(bankName, accountLast4, stamp.minusNanos(1))
            row = build(before?.balance).copy(timestamp = stamp)
        }
        accountBalanceDao.insertBalance(row)
        shiftDerivedRowsAfter(
            bankName, accountLast4, stamp, row.balance - (before?.balance ?: BigDecimal.ZERO), rebuildStartedAt,
            limits = if (row.isLiability) before?.creditLimit to row.creditLimit else null
        )
        row
    }

    /** Whether the account has a row an SMS wrote: one the user keeps by hand (a card or loan too) has none. */
    suspend fun hasSmsBalance(bankName: String, accountLast4: String): Boolean =
        accountBalanceDao.countSmsSourcedBalances(bankName, accountLast4) > 0

    /** True when [transactionId] already has a balance row on the account. */
    suspend fun hasBalanceForTransaction(bankName: String, accountLast4: String, transactionId: Long): Boolean =
        accountBalanceDao.getOwnBalanceRow(bankName, accountLast4, transactionId) != null

    /** The oldest row [transactionId] wrote on the account, or null if it never moved it. */
    suspend fun getOwnBalanceRow(bankName: String, accountLast4: String, transactionId: Long): AccountBalanceEntity? =
        accountBalanceDao.getOwnBalanceRow(bankName, accountLast4, transactionId)

    /**
     * Writes the row a transfer SMS moves the user's other account at the same bank by
     * (its far side, see SmsTransferLinker): the balance just before [at] plus the leg's
     * effect, carried to the derived rows after it as [insertSmsTransactionBalance] does.
     * The row holds no SMS text, so it is never an anchor, and is stamped created now, so a
     * resync never takes it for a row that survived the wipe. A row already stamped [at]
     * keeps its place: the leg goes a millisecond later, as the unique index would
     * replace it. The account fields are its latest row's; a card's or loan's limit is
     * the one in force at [at]. Null, writing nothing, when the account has no row, or its
     * balance before [at] is in another currency than its own now.
     */
    suspend fun insertTransferLegBalance(
        bankName: String,
        accountLast4: String,
        at: LocalDateTime,
        transactionId: Long,
        incoming: Boolean,
        amount: BigDecimal,
        rebuildStartedAt: LocalDateTime? = null
    ): AccountBalanceEntity? = database.withTransaction {
        insertEffectAt(bankName, accountLast4, at, transactionId, rebuildStartedAt) { latest ->
            BalanceCalculator.transferLegEffect(latest.isLiability, incoming, amount)
        }
    }

    /** The row [insertTransferLegBalance] describes, for any [effect] on the account's latest row. */
    private suspend fun insertEffectAt(
        bankName: String,
        accountLast4: String,
        at: LocalDateTime,
        transactionId: Long?,
        rebuildStartedAt: LocalDateTime? = null,
        effect: (latest: AccountBalanceEntity) -> BigDecimal
    ): AccountBalanceEntity? {
        val latest = accountBalanceDao.getLatestBalance(bankName, accountLast4) ?: return null
        var stamp = at
        while (accountBalanceDao.existsBalanceAt(bankName, accountLast4, stamp)) stamp = stamp.plusNanos(1_000_000)
        val prior = accountBalanceDao.getBalanceAtOrBefore(bankName, accountLast4, stamp)
        if (!legAddsToSameCurrency(prior, latest)) return null
        return insertSmsTransactionBalance(bankName, accountLast4, stamp, rebuildStartedAt) { before ->
            latest.copy(
                id = 0,
                balance = (before ?: BigDecimal.ZERO) + effect(latest),
                timestamp = stamp,
                transactionId = transactionId,
                creditLimit = prior?.creditLimit ?: latest.creditLimit,
                smsSource = null,
                sourceType = "TRANSACTION",
                createdAt = LocalDateTime.now()
            )
        }
    }

    /**
     * Whether [insertTransferLegBalance] can write a leg on the account at [at], before any
     * other row is written: the account has a balance, and the one before [at] is in the
     * account's currency now.
     */
    suspend fun canWriteTransferLeg(bankName: String, accountLast4: String, at: LocalDateTime): Boolean {
        val latest = accountBalanceDao.getLatestBalance(bankName, accountLast4) ?: return false
        return legAddsToSameCurrency(accountBalanceDao.getBalanceAtOrBefore(bankName, accountLast4, at), latest)
    }

    /** A leg adds to the balance before it: never one in another currency than the account's now. */
    private fun legAddsToSameCurrency(prior: AccountBalanceEntity?, latest: AccountBalanceEntity) =
        prior == null || prior.currency == latest.currency

    /**
     * Takes back the rows [transactionId] wrote on one account, and what each changed
     * from the derived rows after it, as [removeSmsTransactionBalances] does for all of
     * a transaction's rows. For a transfer's far leg once the account's own SMS for the
     * same money arrived (SmsTransferLinker). True when a row was removed.
     */
    suspend fun removeTransferLegBalance(
        bankName: String,
        accountLast4: String,
        transactionId: Long,
        rebuildStartedAt: LocalDateTime? = null
    ): Boolean = database.withTransaction {
        val rows = accountBalanceDao.getBalancesForTransaction(transactionId)
            .filter { it.bankName == bankName && it.accountLast4 == accountLast4 }
            .sortedByDescending { it.timestamp }
        for (row in rows) takeBack(row, rebuildStartedAt)
        rows.isNotEmpty()
    }

    /**
     * Removes [transactionId]'s balance rows before its SMS is applied again,
     * taking back what each row changed from the derived rows after it, so
     * [insertSmsTransactionBalance] doesn't count it twice (#982).
     */
    suspend fun removeSmsTransactionBalances(transactionId: Long, rebuildStartedAt: LocalDateTime? = null) = database.withTransaction {
        // Newest first: taking back an older row moves the newer ones, which
        // would leave their figures in this list stale.
        for (row in accountBalanceDao.getBalancesForTransaction(transactionId).sortedByDescending { it.timestamp }) {
            takeBack(row, rebuildStartedAt)
        }
    }

    /** Deletes [row] and takes what it changed back from the derived rows after it. */
    private suspend fun takeBack(row: AccountBalanceEntity, rebuildStartedAt: LocalDateTime?) {
        accountBalanceDao.deleteBalanceById(row.id)
        val before = accountBalanceDao.getBalanceAtOrBefore(row.bankName, row.accountLast4, row.timestamp)
        val delta = (before?.balance ?: BigDecimal.ZERO) - row.balance
        shiftDerivedRowsAfter(
            row.bankName, row.accountLast4, row.timestamp, delta, rebuildStartedAt,
            // With no limit before it, the limit moves with the balance, as inserting the row moved it:
            // handing on "no limit" would wipe the limit of every row after.
            limits = if (row.isLiability) row.creditLimit to (before?.creditLimit ?: row.creditLimit?.plus(delta)) else null
        )
    }

    /**
     * Adds [delta] to the derived rows after [at], up to the next anchor.
     * [limits] (card and loan rows only) is the limit of the row before [at]'s
     * change and after it. A later row whose limit equals the limit before it
     * copied that limit (or the user set it), so it takes the new one; any other
     * limit was worked out as stated available + balance, so it moves by [delta]
     * and its available stays what the bank said.
     */
    private suspend fun shiftDerivedRowsAfter(
        bankName: String,
        accountLast4: String,
        at: LocalDateTime,
        delta: BigDecimal,
        rebuildStartedAt: LocalDateTime?,
        limits: Pair<BigDecimal?, BigDecimal?>? = null
    ) {
        if (delta.signum() == 0 && (limits == null || limits.first.sameAs(limits.second))) return
        var (oldLimit, newLimit) = limits ?: (null to null)
        var after = at
        // A page at a time, so the walk reads only the rows up to the first anchor.
        while (true) {
            val page = accountBalanceDao.getBalanceRowsAfterPage(bankName, accountLast4, after, rebuildStartedAt, WALK_PAGE)
            for (later in page) {
                if (!later.derived) return
                if (limits == null) {
                    accountBalanceDao.updateBalanceById(later.id, later.balance + delta)
                    continue
                }
                val limit = if (later.creditLimit.sameAs(oldLimit)) newLimit else later.creditLimit?.plus(delta)
                accountBalanceDao.updateBalanceAndLimitById(later.id, later.balance + delta, limit)
                oldLimit = later.creditLimit
                newLimit = limit
            }
            if (page.size < WALK_PAGE) return
            after = page.last().timestamp
        }
    }

    private fun BigDecimal?.sameAs(other: BigDecimal?) = if (this == null || other == null) this == other else compareTo(other) == 0

    fun getLatestBalanceFlow(bankName: String, accountLast4: String): Flow<AccountBalanceEntity?> {
        return accountBalanceDao.getLatestBalanceFlow(bankName, accountLast4)
    }

    fun getAllLatestBalances(): Flow<List<AccountBalanceEntity>> {
        return accountBalanceDao.getAllLatestBalances()
    }

    /** Which profile each account and linked card belongs to; see [buildProfileAccountKeys]. */
    fun profileAccountKeys(): Flow<Map<Long, Set<String>>> =
        combine(getAllLatestBalances(), database.cardDao().getAllCards(), ::buildProfileAccountKeys)

    /** [ignored] with the cards linked to those accounts; see [IgnoredAccountsStore.withLinkedCards]. */
    suspend fun withLinkedCards(ignored: Set<String>): Set<String> = IgnoredAccountsStore.withLinkedCards(
        ignored, database.cardDao().getAllCards().first(), getAllLatestBalancesOnce()
    )

    /** Every balance row of every account, newest first. */
    fun getAllBalances(): Flow<List<AccountBalanceEntity>> = accountBalanceDao.getAllBalances()

    /** (bankName, last4) of accounts with no real balance yet; see [BalanceCalculator.unanchoredAccounts]. */
    fun getUnanchoredAccounts(): Flow<Set<Pair<String, String>>> =
        accountBalanceDao.getBalanceSourceRows().map(BalanceCalculator::unanchoredAccounts)

    fun getBalanceHistory(
        bankName: String,
        accountLast4: String,
        startDate: LocalDateTime,
        endDate: LocalDateTime
    ): Flow<List<AccountBalanceEntity>> {
        return accountBalanceDao.getBalanceHistory(bankName, accountLast4, startDate, endDate)
    }

    /**
     * Inserts a balance record from a transaction if it has balance information.
     * Preserves the existing account's profileId if one exists.
     */
    suspend fun insertBalanceFromTransaction(
        bankName: String?,
        accountLast4: String?,
        balance: BigDecimal?,
        creditLimit: BigDecimal? = null,
        timestamp: LocalDateTime,
        transactionId: Long?,
        isCreditCard: Boolean = false
    ) {
        if (bankName != null && accountLast4 != null && (balance != null || creditLimit != null)) {
            val existing = getLatestBalance(bankName, accountLast4)
            val balanceEntity = AccountBalanceEntity(
                bankName = bankName,
                accountLast4 = accountLast4,
                balance = balance ?: BigDecimal.ZERO,
                timestamp = timestamp,
                transactionId = transactionId,
                creditLimit = creditLimit,
                isCreditCard = isCreditCard,
                accountType = BalanceCalculator.preservedAccountType(existing),
                // Nothing here says the currency: the account keeps its own.
                currency = existing?.currency ?: "INR",
                profileId = existing?.profileId ?: ProfileEntity.PERSONAL_ID,
                alias = existing?.alias,
                lowBalanceThreshold = existing?.lowBalanceThreshold
            ).withAccountFieldsOf(existing)
            insertBalance(balanceEntity)
        }
    }

    /**
     * Inserts a balance update from a balance notification SMS.
     * Preserves the existing account's profileId if one exists. Without a
     * [currency] (a card link), the account keeps its own: a row in another
     * currency would read as a change of currency and drop the card's bill.
     */
    suspend fun insertBalanceUpdate(
        bankName: String,
        accountLast4: String,
        balance: BigDecimal,
        timestamp: LocalDateTime,
        smsSource: String? = null,
        sourceType: String? = null,
        currency: String? = null
    ): Long {
        val existing = getLatestBalance(bankName, accountLast4)
        val balanceEntity = AccountBalanceEntity(
            bankName = bankName,
            accountLast4 = accountLast4,
            balance = balance,
            timestamp = timestamp,
            transactionId = null,
            smsSource = smsSource?.take(500),  // Limit to 500 chars
            sourceType = sourceType,
            // A balance notice says nothing about the account's kind, so it keeps the
            // card flag and limit like the type; dropping them moved a card's debt
            // into the bank total whenever its newest row was a balance notice.
            isCreditCard = existing?.isCreditCard ?: false,
            creditLimit = existing?.creditLimit,
            accountType = BalanceCalculator.preservedAccountType(existing),
            currency = currency ?: existing?.currency ?: "INR",
            profileId = existing?.profileId ?: ProfileEntity.PERSONAL_ID,
            alias = existing?.alias,
            lowBalanceThreshold = existing?.lowBalanceThreshold
        ).withAccountFieldsOf(existing)
        return insertBalance(balanceEntity)
    }

    suspend fun getBalanceHistoryForAccount(bankName: String, accountLast4: String): List<AccountBalanceEntity> {
        return accountBalanceDao.getBalanceHistoryForAccount(bankName, accountLast4)
    }

    suspend fun deleteBalanceById(id: Long) {
        accountBalanceDao.deleteBalanceById(id)
    }

    suspend fun deleteBalancesForTransaction(transactionId: Long): Int {
        return accountBalanceDao.deleteBalancesForTransaction(transactionId)
    }

    suspend fun updateBalanceById(id: Long, newBalance: BigDecimal) {
        accountBalanceDao.updateBalanceById(id, newBalance)
    }

    suspend fun getBalanceCountForAccount(bankName: String, accountLast4: String): Int {
        return accountBalanceDao.getBalanceCountForAccount(bankName, accountLast4)
    }

    suspend fun getAccountLast4sForBank(bankName: String): List<String> {
        return accountBalanceDao.getAccountLast4sForBank(bankName)
    }

    /**
     * Atomically remove a phantom GPay-residue account (#456). Re-checks the
     * qualification and deletes inside ONE transaction, so a concurrent balance
     * insert landing between the check and the delete can't be erased. Deletes only
     * when, together: the account has no surviving transaction, it has balance rows,
     * every row is transaction-derived (no independent balance-only/manual/opening
     * signal), and NO row is still linked to a transaction id (a real account whose
     * transactions were merely soft-deleted keeps its transaction_id). Returns the
     * number of balance rows removed, or 0 if it no longer qualifies.
     */
    suspend fun deletePhantomGPayAccountIfQualifies(bankName: String, accountLast4: String): Int =
        database.withTransaction {
            when {
                transactionDao.countActiveTransactionsForAccount(bankName, accountLast4) > 0 -> 0
                accountBalanceDao.getBalanceCountForAccount(bankName, accountLast4) == 0 -> 0
                accountBalanceDao.countIndependentBalances(bankName, accountLast4) > 0 -> 0
                accountBalanceDao.countTransactionLinkedBalances(bankName, accountLast4) > 0 -> 0
                else -> accountBalanceDao.deleteAccount(bankName, accountLast4)
            }
        }

    suspend fun deleteAccount(bankName: String, accountLast4: String): Int {
        return accountBalanceDao.deleteAccount(bankName, accountLast4)
    }

    suspend fun updateAccountBankName(oldBankName: String, accountLast4: String, newBankName: String): Int {
        return database.withTransaction {
            database.moveScopedBudgets(oldBankName, accountLast4, to = newBankName to accountLast4)
            val ids = transactionDao.getAccountTransferLegRefIds(oldBankName, accountLast4)
            val now = LocalDateTime.now()
            for (batch in ids.chunked(500)) {
                transactionDao.retargetTransferLegRefs(batch, oldBankName, newBankName, accountLast4, accountLast4, now)
            }
            transactionDao.mergeAccountTransactions(oldBankName, accountLast4, newBankName, accountLast4, now)
            accountBalanceDao.updateAccountBankName(oldBankName, accountLast4, newBankName)
                // A transfer that named only the last 4 now names the account in full (#1830).
                .also { transactionDao.refreshAllCountsAsSpending() }
        }.also {
            // Apart from the rename, like the rearm: worst case is one repeated alert.
            runCatching { userPreferencesRepository.moveLowBalanceAlert(oldBankName, accountLast4, newBankName) }
        }
    }

    suspend fun updateStatementDay(bankName: String, accountLast4: String, statementDay: Int?): Int {
        return accountBalanceDao.updateStatementDay(bankName, accountLast4, statementDay)
    }

    /** See [AccountBalanceDao.deleteRebuildableBalances]. */
    suspend fun deleteRebuildableBalances() {
        accountBalanceDao.deleteRebuildableBalances()
    }

    suspend fun setAccountProfile(bankName: String, accountLast4: String, profileId: Long): Int {
        return accountBalanceDao.setAccountProfile(bankName, accountLast4, profileId)
    }

    /** The user picked [currency] for the account: its rows in it are trusted to be in it. */
    suspend fun setCurrencyChosen(bankName: String, accountLast4: String, currency: String): Int =
        accountBalanceDao.setCurrencyChosen(bankName, accountLast4, currency)

    suspend fun setAccountAlias(bankName: String, accountLast4: String, alias: String?): Int {
        return accountBalanceDao.setAccountAlias(bankName, accountLast4, alias)
    }

    /**
     * Changes an account's type on all of its balance rows, like alias/profile (#792).
     * `is_credit_card` follows the type so the card-only paths (credit limit,
     * Credit Cards section) switch with it. Balance figures are not touched: only
     * how the balance is counted from now on changes. Of the transactions, only
     * counts_as_spending follows the type (#1830).
     */
    suspend fun setAccountType(bankName: String, accountLast4: String, type: AccountType): Int =
        database.withTransaction {
            accountBalanceDao.updateAccountType(
                bankName, accountLast4, type.toDatabaseString(), isCreditCard = type == AccountType.CREDIT
            ).also {
                // Transfers into it count as spending exactly while it's a Loan account (#1830),
                // and as invested exactly while it's an Investment one (#1799).
                transactionDao.refreshCountsAsSpendingInto(bankName, accountLast4)
                transactionDao.refreshAllCountsAsSpending()
                // What was put in isn't known yet: start from no gain, for the user to correct.
                if (type == AccountType.INVESTMENT) {
                    val latest = accountBalanceDao.getLatestBalance(bankName, accountLast4)
                    if (latest != null && latest.investedBase == null) setInvested(latest, latest.balance)
                }
            }
        }

    /**
     * Makes sure a card the user just marked CREDIT has its own credit card
     * account, keyed by the card's last 4. Without it the card shows nowhere
     * until an SMS for it is processed: the unlinked list holds debit cards
     * only, and the accounts list reads balance rows.
     *
     * [bankName] is the bank the card's SMS are stored under: the card's name
     * before this edit, since the parser keeps using it even when the user
     * renames the card. The account is made there so the card's next SMS lands
     * on it.
     *
     * - Already a credit card account (the card's own, from SMS read while it
     *   was a credit card): left alone, typed CREDIT if it had no type.
     * - An account the live receiver wrote as a bank account while the card was
     *   an unlinked debit card (no type set, every row a TRANSACTION row of this
     *   card's own transactions, each still the figure that transaction gave): a
     *   spend lowered it, so relabelling it would read the debt as money the bank
     *   owes. Its rows are dropped and the card's transactions replayed.
     * - Any other existing account (a type the user set, or rows from elsewhere,
     *   including figures corrected in Balance History) may be a real bank
     *   account sharing the bank and last 4: left as it is, and false returned so
     *   the switch is refused rather than retyping it (#792).
     * - Otherwise the account is built from the card's transactions, replayed in
     *   time order, each moving what is owed by its ledger type, so a paired
     *   repayment counts. An unpaired transfer that names the card, filed under
     *   the account it came from (a repayment from the bank), is read as the
     *   card's Account details list reads it and moves what is owed by its
     *   direction.
     *
     * A balance stated in those SMS is not used: they were read while the card
     * was a debit card, so it can be an available balance, not what is owed.
     * A Rebuild from scratch drops it too for SMS the parser did not type CREDIT
     * (BalanceCalculator.statedBalanceOf, #1697), and uses it only for those it did.
     * Their stored `balance_after` is left as it is here.
     *
     * Replayed rows are written as the live path writes them, so an SMS saved
     * later but dated earlier moves them (see [insertSmsTransactionBalance]): a
     * row keeps its SMS as `smsSource` only when that SMS stated no balance, and
     * a repayment from the bank has none, since its SMS is the bank's. When the
     * card has no SMS of its own, a MANUAL zero row opens the history instead,
     * dated a second before its first transaction or [cardCreatedAt], whichever
     * is earlier (at [cardCreatedAt] when it has none): it has no transaction,
     * so "Delete all transactions" leaves the account in place.
     *
     * The account keeps the currency it has; a new one takes its bank parser's
     * currency, else the one its transactions share, else INR. A transaction in
     * another currency leaves the balance as it is (see BalanceCalculator).
     *
     * The check, the read and the writes share one transaction, so a
     * transaction edited meanwhile either lands before the replay reads it or
     * finds the new account to adjust.
     *
     * @return false when another account already holds the card's bank and
     *   last 4 and was left as it is; true when the card has its account.
     */
    suspend fun ensureCreditCardAccount(
        bankName: String,
        cardLast4: String,
        cardCreatedAt: LocalDateTime
    ): Boolean = database.withTransaction {
        val existing = accountBalanceDao.getLatestBalance(bankName, cardLast4)
        if (existing != null && existing.isCreditCard &&
            (existing.accountType == null || existing.accountType == AccountType.CREDIT.toDatabaseString())
        ) {
            if (existing.accountType == null) setAccountType(bankName, cardLast4, AccountType.CREDIT)
            return@withTransaction true
        }
        // The card's own rows, plus transfers filed under another account that name
        // it, as its Account details list shows them (a repayment from the bank).
        val key = TransferRows.accountKey(bankName, cardLast4)
        fun filedHere(txn: TransactionEntity) = txn.bankName == bankName && txn.accountNumber == cardLast4
        // A transfer naming the card from another account's SMS. The card's own transfer
        // SMS names the card with its bank too (#1742), and is still its own row.
        fun isLeg(txn: TransactionEntity) =
            !(filedHere(txn) && txn.smsBody != null) && TransferRows.isStandaloneTransferFor(txn, key)
        val transactions = transactionDao.getTransactionsByAccountOnce(bankName, cardLast4)
            .filter { filedHere(it) || isLeg(it) }
            .sortedWith(compareBy<TransactionEntity> { it.dateTime }.thenBy { it.id })
        if (existing != null) {
            val rows = accountBalanceDao.getBalanceHistoryForAccount(bankName, cardLast4)
            if (existing.accountType != null || !isUntouchedLiveDebitAccount(rows, transactions, key)) {
                return@withTransaction false
            }
            accountBalanceDao.deleteAccount(bankName, cardLast4)
        }
        val accountCurrency = existing?.currency
            ?: CurrencyFormatter.resolveAccountCurrency(
                sourceType = null,
                storedCurrency = transactions.map { it.currency }.distinct().singleOrNull() ?: "INR",
                bankName = bankName,
                currencyChosen = false
            )
        // Rows the live path writes without an SMS, so a back-dated SMS shifts
        // them: one whose SMS stated a balance (the replay doesn't hold that
        // figure), and a repayment from the bank (its SMS is the bank's).
        fun keepsSms(txn: TransactionEntity) =
            txn.smsBody != null && txn.balanceAfter == null && !isLeg(txn)

        // A rebuilt account keeps what the user set on it.
        fun row(
            balance: BigDecimal,
            timestamp: LocalDateTime,
            sourceType: String,
            txn: TransactionEntity?
        ) = AccountBalanceEntity(
            bankName = bankName,
            accountLast4 = cardLast4,
            balance = balance,
            timestamp = timestamp,
            transactionId = txn?.id,
            isCreditCard = true,
            smsSource = txn?.takeIf { keepsSms(it) }?.smsBody?.take(500),
            accountType = AccountType.CREDIT.toDatabaseString(),
            currency = accountCurrency,
            sourceType = sourceType,
            profileId = existing?.profileId ?: ProfileEntity.PERSONAL_ID,
            alias = existing?.alias,
            lowBalanceThreshold = existing?.lowBalanceThreshold
        ).withAccountFieldsOf(existing)

        // Only for a card with no SMS of its own: it stops a back-dated SMS's shift.
        val hasOwnSms = transactions.any { it.smsBody != null && !isLeg(it) }
        if (!hasOwnSms) {
            val anchorAt = transactions.firstOrNull()?.dateTime
                ?.let { minOf(it, cardCreatedAt).minusSeconds(1) }
                ?: cardCreatedAt
            accountBalanceDao.insertBalance(row(BigDecimal.ZERO, anchorAt, SOURCE_MANUAL, txn = null))
        }
        var running = BigDecimal.ZERO
        for (txn in transactions) {
            running = balanceAfterOn(
                txn = txn,
                key = key,
                byDirection = isLeg(txn),
                explicitBalance = null,
                isCreditCard = true,
                accountCurrency = accountCurrency,
                before = running
            )
            accountBalanceDao.insertBalance(row(running, txn.dateTime, "TRANSACTION", txn))
        }
        true
    }

    /**
     * True when [rows] are exactly what the live receiver writes for an
     * unlinked debit card's [transactions]: each a TRANSACTION row of one of
     * them, holding the figure that transaction gave from the row before it.
     *
     * A transaction's first row is the one it was booked with. Any later row of
     * the same transaction is a correction an edit added (stamped when the edit
     * was made), so the first row is checked against the amount the transaction
     * had then: today's figure less what those corrections added since. A row the
     * user corrected in Balance History keeps its source and transaction but not
     * that figure, so the account is not rebuilt over it.
     */
    private fun isUntouchedLiveDebitAccount(
        rows: List<AccountBalanceEntity>,
        transactions: List<TransactionEntity>,
        key: String
    ): Boolean {
        if (transactions.isEmpty() || rows.isEmpty()) return false
        val byId = transactions.associateBy { it.id }
        val sorted = rows.sortedWith(compareBy<AccountBalanceEntity> { it.timestamp }.thenBy { it.id })
        if (sorted.any { it.sourceType != "TRANSACTION" || it.transactionId !in byId }) return false

        val booked = mutableSetOf<Long>()
        val editsAfter = mutableMapOf<Long, BigDecimal>()
        var previous: BigDecimal? = null
        for (row in sorted) {
            val txnId = row.transactionId!!
            if (!booked.add(txnId)) {
                val moved = row.balance - (previous ?: return false)
                editsAfter[txnId] = (editsAfter[txnId] ?: BigDecimal.ZERO) + moved
            }
            previous = row.balance
        }

        val checked = mutableSetOf<Long>()
        var before: BigDecimal? = null
        for (row in sorted) {
            val txn = byId.getValue(row.transactionId!!)
            if (checked.add(txn.id)) {
                // The receiver books a row filed under the card by its type; a
                // transfer filed elsewhere reached the card as a leg, by direction.
                val filedHere = txn.bankName == row.bankName && txn.accountNumber == row.accountLast4
                val now = balanceAfterOn(
                    txn = txn,
                    key = key,
                    byDirection = !filedHere && TransferRows.isStandaloneTransferFor(txn, key),
                    explicitBalance = txn.balanceAfter,
                    isCreditCard = row.isCreditCard,
                    accountCurrency = row.currency,
                    before = before
                )
                // A stated balance is the bank's figure whatever the amount became.
                val expected = if (txn.balanceAfter != null) now else now - (editsAfter[txn.id] ?: BigDecimal.ZERO)
                if (expected.compareTo(row.balance) != 0) return false
            }
            before = row.balance
        }
        return true
    }

    /**
     * The balance account [key] has after [txn], from [before]. With [byDirection],
     * [txn] is an unpaired transfer naming the account, which moves it as the live
     * path moves a transfer leg: money in lowers what a card owes, money out raises
     * it. A transfer in another currency leaves it as it was, like any transaction.
     */
    private fun balanceAfterOn(
        txn: TransactionEntity,
        key: String,
        byDirection: Boolean,
        explicitBalance: BigDecimal?,
        isCreditCard: Boolean,
        accountCurrency: String,
        before: BigDecimal?
    ): BigDecimal {
        if (!byDirection) {
            return BalanceCalculator.balanceAfter(
                explicitBalance = explicitBalance,
                isCreditCard = isCreditCard,
                // As the live path booked it: a transfer filed here moves the card as its named leg.
                transactionType = txn.bankName?.let { bank ->
                    txn.accountNumber?.let { BalanceCalculator.ownLegType(txn.ledgerType(), txn, bank, it) }
                } ?: txn.ledgerType(),
                transactionAmount = txn.amount,
                transactionCurrency = txn.currency,
                accountCurrency = accountCurrency,
                currentBalance = before
            )
        }
        val start = before ?: BigDecimal.ZERO
        if (txn.currency != accountCurrency) return start
        fun names(bank: String?, account: String?) =
            bank != null && account != null && TransferRows.accountKey(bank, account) == key
        var moved = start
        if (names(txn.toBankName, txn.toAccount)) {
            moved += BalanceCalculator.transferLegEffect(isCreditCard, incoming = true, txn.amount)
        }
        if (names(txn.fromBankName, txn.fromAccount)) {
            moved += BalanceCalculator.transferLegEffect(isCreditCard, incoming = false, txn.amount)
        }
        return moved
    }

    /**
     * Puts [snapshot]'s type and card flag back on the account's rows that lost
     * them, e.g. rows a force resync rebuilt from balance-only SMS (#792). Only
     * untyped rows are touched, so a type the user set after the snapshot (an
     * edit made while the resync ran re-tags every row) is never undone. No-op
     * for an untyped snapshot.
     */
    suspend fun restoreAccountType(snapshot: AccountBalanceEntity): Int {
        val type = snapshot.accountType ?: return 0
        return database.withTransaction {
            accountBalanceDao.fillMissingAccountType(snapshot.bankName, snapshot.accountLast4, type, snapshot.isCreditCard)
                // Transfers saved while the type was gone missed their EMI flag (#1830).
                .also { if (it > 0) transactionDao.refreshAllCountsAsSpending() }
        }
    }

    /** Sets (or, with nulls, clears) a credit card's bill on all of its rows. */
    suspend fun setCardBill(
        bankName: String,
        accountLast4: String,
        dueDay: Int?,
        amount: BigDecimal?,
        asOf: LocalDateTime? = amount?.let { LocalDateTime.now() },
    ): Int = accountBalanceDao.setCardBill(bankName, accountLast4, dueDay, amount, asOf)

    /**
     * Puts [snapshot]'s account-level fields (statement and due day, card bill) back
     * on the rows of [bankName]/[accountLast4] that don't have them. A force resync rebuilds an
     * account's rows and a merge moves it, and neither may lose what the user set.
     * The bill amount goes only onto rows in [snapshot]'s currency.
     */
    suspend fun keepAccountFields(
        snapshot: AccountBalanceEntity,
        bankName: String = snapshot.bankName,
        accountLast4: String = snapshot.accountLast4,
    ): Int = accountBalanceDao.fillMissingAccountFields(
        bankName = bankName,
        accountLast4 = accountLast4,
        statementDay = snapshot.statementDay,
        dueDay = snapshot.cardDueDay,
        billAmount = snapshot.cardBillAmount,
        billAsOf = snapshot.cardBillAsOf,
        billCurrency = snapshot.currency,
    )

    /**
     * Sets (or clears, with null) the per-account low-balance alert threshold
     * across all of the account's balance rows. (#509)
     */
    suspend fun setLowBalanceThreshold(bankName: String, accountLast4: String, threshold: BigDecimal?): Int {
        val updated = accountBalanceDao.setLowBalanceThreshold(bankName, accountLast4, threshold)
        accountBalanceDao.getLatestBalance(bankName, accountLast4)?.let {
            rearmLowBalanceAlert(bankName, accountLast4, it.balance, threshold)
        }
        return updated
    }

    /**
     * Above the threshold, or with none: the next dip is news again. Done at the
     * write, not in MoneyAlertWorker, which only sees the newest figure and doesn't
     * run after an edit. Never fails the write around it; worst case is one missed alert.
     * Fire-and-forget so a caller inside a database transaction is never held up by it.
     * The job waits for the caller's write to end, then clears the flag; a recovery clears it
     * even if the balance has dipped again by then, so the new dip alerts. A recovery that
     * rolled back can cost one repeated alert. At most one job per account is queued.
     */
    private fun rearmLowBalanceAlert(
        bankName: String,
        accountLast4: String,
        balance: BigDecimal,
        threshold: BigDecimal?
    ) {
        if (threshold != null && balance <= threshold) return
        val key = bankName to accountLast4
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                runCatching {
                    // Barrier only: queues behind the caller's open write, so the claim runs after it ends.
                    database.withTransaction { pendingRearm.remove(key, coroutineContext[Job]) }
                    userPreferencesRepository.claimLowBalanceAlert(bankName, accountLast4, isLow = false)
                }
            } finally {
                pendingRearm.remove(key, coroutineContext[Job])
                rearmJobs.remove(coroutineContext[Job])
            }
        }
        if (pendingRearm.putIfAbsent(key, job) != null) {
            job.cancel()
            return
        }
        rearmJobs.add(job)
        job.start()
    }

    /** Lets a check that reads the alert flag run after the resets queued before it. */
    suspend fun awaitLowBalanceRearms() {
        rearmJobs.toList().joinAll()
    }

    /**
     * Atomically shift account balances to reflect replacing [original] with
     * [updated] — the single owner of "what does this edit do to balances".
     * Pass `updated = null` for a deletion. Wrapped in a Room transaction so a
     * crash mid-sequence can't leave accounts half-reverted.
     *
     * Covers every shape of change: type or amount edits on the same account
     * (netted into one corrective row), account moves (revert the old account,
     * apply to the new), and TRANSFER conversions in either direction (legs
     * reverted/applied per account, credit-card aware). Manual/cash accounts are
     * skipped for the assigned account — their balance is *derived*, so callers
     * recompute them — while manual transfer *legs* are recomputed here, since
     * no caller tracks leg accounts.
     *
     * A change to a transaction that already moved an SMS account's rows (its own
     * balance row is found by its transaction id) is made in place: the own row and
     * every derived row after it move by the change, stopping at the first later row
     * whose SMS stated the balance (a bank-stated balance wins), so the latest balance
     * moves only when no such row follows. No row is written. A transaction with no
     * row on the account never reached its balance, so taking it back or putting it
     * back changes nothing. Only an edit that puts a transaction on an account it had
     * no row on (an account move, a conversion to a transfer) writes a new one: a
     * message's payment moved to an account at its own time, so a later bank-stated
     * balance stands (#801), anything else a signed row stamped now, the latest figure
     * being all it has to go on (#636).
     */
    suspend fun applyTransactionBalanceShift(
        original: TransactionEntity?,
        updated: TransactionEntity?
    ) {
        database.withTransaction {
            val origKey = singleAccountKey(original)
            val updKey = singleAccountKey(updated)

            // Same-account non-transfer edit: the net moves the transaction's own row
            // and the derived rows after it, up to the next bank-stated balance.
            if (origKey != null && origKey == updKey) {
                val (bank, acct) = origKey
                if (!isManualAccount(bank, acct)) {
                    val own = ownBalanceRow(bank, acct, updated!!.id)
                    if (own != null) {
                        // Each side in its own currency: never one amount minus the other's.
                        val net = effectOn(own, updated) {
                            BalanceCalculator.signedBalanceEffect(own.isLiability, updated.ledgerType(), updated.amount)
                        } - effectOn(own, original!!) {
                            BalanceCalculator.signedBalanceEffect(own.isLiability, original.ledgerType(), original.amount)
                        }
                        shiftRowAndDerivedAfter(own, net)
                    }
                }
                return@withTransaction
            }

            if (original != null) {
                if (original.transactionType == TransactionType.TRANSFER && !original.isPairedTransferLeg) {
                    shiftTransferLeg(original.fromAccount, incoming = false, revert = true,
                        original.amount, updated?.id, original.fromBankName, original)
                    shiftTransferLeg(original.toAccount, incoming = true, revert = true,
                        original.amount, updated?.id, original.toBankName, original)
                } else if (origKey != null) {
                    shiftSingleAccount(origKey, original.ledgerType(), original.amount,
                        revert = true, updated?.id, original)
                }
            }
            if (updated != null) {
                if (updated.transactionType == TransactionType.TRANSFER && !updated.isPairedTransferLeg) {
                    // A side the transfer already named keeps to its own row: one it never moved
                    // (an SMS transfer's other account, booked by its own SMS) gets no row now.
                    val wasTransfer = original != null &&
                        original.transactionType == TransactionType.TRANSFER && !original.isPairedTransferLeg
                    // A bankless side that is the row's own account is at the row's own bank.
                    fun at(t: TransactionEntity, acct: String?, bank: String?) =
                        acct to (bank ?: t.bankName?.takeIf { t.accountNumber == acct })
                    val newFrom = !wasTransfer || at(original!!, original.fromAccount, original.fromBankName) !=
                        at(updated, updated.fromAccount, updated.fromBankName)
                    val newTo = !wasTransfer || at(original!!, original.toAccount, original.toBankName) !=
                        at(updated, updated.toAccount, updated.toBankName)
                    shiftTransferLeg(updated.fromAccount, incoming = false, revert = false,
                        updated.amount, updated.id, updated.fromBankName, updated, original != null && newFrom)
                    shiftTransferLeg(updated.toAccount, incoming = true, revert = false,
                        updated.amount, updated.id, updated.toBankName, updated, original != null && newTo)
                } else if (updKey != null) {
                    shiftSingleAccount(updKey, updated.ledgerType(), updated.amount,
                        revert = false, updated.id, updated, original != null)
                }
            }
        }
    }

    /**
     * Reflects a newly-inserted transaction ([transactionId]) on
     * its account's running balance. Manual/cash accounts are recomputed from
     * their transactions (so back-dated or later-edited rows stay correct); an
     * SMS-tracked account gets a signed "TRANSACTION" delta snapshot off its
     * latest row. No-op when the account has no balance row yet (an SMS account
     * we've never seen a balance for) — there's no anchor to move.
     *
     * The transaction MUST already be persisted before calling this. Callers
     * that support manual accounts must also call [ensureManualOpening] BEFORE
     * inserting the transaction, so the opening anchor is derived from the
     * pre-insert balance. Shared by manual add (AddTransactionUseCase),
     * subscription mark-as-paid and income-autopay (#570) so all three obey one
     * balance rule. An amount in another [currency] than the account's never moves it
     * (never sum across currencies, #1651): a manual account's sum leaves it out, and an
     * SMS-tracked one gets no row.
     */
    suspend fun applyTransactionToBalance(
        bankName: String,
        accountLast4: String,
        amount: BigDecimal,
        type: TransactionType,
        transactionId: Long,
        currency: String
    ) {
        if (isManualAccount(bankName, accountLast4)) {
            recomputeManualBalance(bankName, accountLast4)
            return
        }
        val currentAccount = getLatestBalance(bankName, accountLast4) ?: return
        if (!takesNewAmount(currentAccount, currency)) return
        // Credit-card aware (#636): a purchase on a card must *raise* its
        // outstanding, which the old debit-only formula got backwards.
        val effect = BalanceCalculator.signedBalanceEffect(currentAccount.isLiability, type, amount)
        if (effect.signum() == 0) return
        insertBalance(
            currentAccount.copy(
                id = 0,
                balance = currentAccount.balance + effect,
                // Stamped now, not [date]: a back-dated add stamped into the past
                // would lose the ORDER BY timestamp DESC race to the row it was
                // computed from and never become the visible balance.
                timestamp = LocalDateTime.now(),
                transactionId = transactionId,
                sourceType = "TRANSACTION",
                smsSource = null
            )
        )
    }

    /**
     * Atomically insert [transaction] and reflect it on its account's balance,
     * so a crash can't leave the transaction persisted (its dedup hash then
     * blocking any retry) while the balance was never moved — a gap that would
     * permanently short a hash-guarded autopay/mark-paid cycle. Wraps the
     * opening-anchor pin, the insert, and [applyTransactionToBalance] in one
     * Room transaction. Returns the new row id (-1 on a dedup-conflict insert).
     * Pass a null account to insert with no balance side effect.
     */
    suspend fun insertTransactionWithBalance(
        transaction: TransactionEntity,
        bankName: String?,
        accountLast4: String?,
        joinTrip: Boolean = true
    ): Long = database.withTransaction {
        if (bankName != null && accountLast4 != null) {
            ensureManualOpening(bankName, accountLast4)
        }
        // A running trip (#1463) claims manual adds here; scheduled templates opt out.
        val row = if (joinTrip) transactionDao.withTripGroup(listOf(transaction)).single() else transaction
        val rowId = transactionDao.insertTransaction(row)
        if (joinTrip && rowId != -1L && row.groupId != null) transactionDao.clearDanglingGroup(rowId)
        // Into a Loan account it's an EMI, spending in the totals (#1830).
        if (rowId != -1L && row.transactionType == TransactionType.TRANSFER) transactionDao.refreshCountsAsSpending(listOf(rowId))
        if (rowId != -1L && bankName != null && accountLast4 != null) {
            applyTransactionToBalance(
                bankName = bankName,
                accountLast4 = accountLast4,
                amount = transaction.amount,
                // A paired transfer's row moves its own account, as the money out or in it is.
                type = transaction.ledgerType(),
                transactionId = rowId,
                currency = transaction.currency
            )
        }
        rowId
    }

    /**
     * Atomically insert a manual TRANSFER [transaction] and move BOTH legs'
     * balances as one Room transaction, so a crash can never leave the money
     * debited from one account but never credited to the other (or vice-versa).
     * The [transaction] must already carry `transactionType = TRANSFER`,
     * `fromAccount = fromLast4` and `toAccount = toLast4`.
     *
     * The two legs use different balance mechanics, mirroring the rest of this
     * class:
     *  - Manual/cash accounts have a *derived* balance (opening + Σtxns, with
     *    TRANSFER handled by `from_account`/`to_account` in [signedTransactionSum]).
     *    Once the row is inserted, [recomputeManualBalance] re-derives the figure —
     *    no explicit delta needed. Opening anchors for both legs are pinned from
     *    the PRE-insert snapshot via [ensureManualOpening] before the insert, so
     *    the recompute includes this new transfer exactly once.
     *  - SMS-tracked accounts have a bank-reported balance, so we snapshot a signed
     *    "TRANSACTION" delta off the latest row via [insertBalanceDelta]
     *    (money out on the FROM leg, in on the TO leg, sign-flipped for credit
     *    cards). No-op if that account has no balance row yet.
     *
     * Returns the new row id (-1 on a dedup-conflict insert, in which case no
     * balance is moved).
     */
    suspend fun insertTransferWithBalance(
        transaction: TransactionEntity,
        fromBankName: String,
        fromLast4: String,
        toBankName: String,
        toLast4: String
    ): Long = database.withTransaction {
        // Pin opening anchors from the PRE-insert snapshot for manual accounts (both legs).
        ensureManualOpening(fromBankName, fromLast4)
        ensureManualOpening(toBankName, toLast4)
        val rowId = transactionDao.insertTransaction(transaction.copy(
            fromBankName = fromBankName, toBankName = toBankName
        ))
        if (rowId != -1L) {
            // Into a Loan account it's an EMI: spending in the totals (#1830).
            transactionDao.refreshCountsAsSpending(listOf(rowId))
            // FROM leg: money out. Bank-aware so a shared last4 (Kotak ••9999 vs
            // HDFC ••9999) debits the account the user actually picked. Legs are
            // credit-card aware: money arriving at a card pays down outstanding.
            if (isManualAccount(fromBankName, fromLast4)) {
                recomputeManualBalance(fromBankName, fromLast4)
            } else {
                getLatestBalance(fromBankName, fromLast4)?.let { latest ->
                    val effect = BalanceCalculator.transferLegEffect(latest.isLiability, incoming = false, transaction.amount)
                    // now() not dateTime: a back-dated leg must still postdate
                    // the latest row to become the visible balance.
                    insertBalanceDelta(fromBankName, fromLast4, effect, LocalDateTime.now(), rowId)
                }
            }
            // TO leg: money in.
            if (isManualAccount(toBankName, toLast4)) {
                recomputeManualBalance(toBankName, toLast4)
            } else {
                getLatestBalance(toBankName, toLast4)?.let { latest ->
                    val effect = BalanceCalculator.transferLegEffect(latest.isLiability, incoming = true, transaction.amount)
                    insertBalanceDelta(toBankName, toLast4, effect, LocalDateTime.now(), rowId)
                }
            }
        }
        rowId
    }

    /**
     * Runs [write] (the soft/hard delete of [transaction]) between pinning the
     * manual openings and shifting balances, in one transaction. Pinned after the
     * write, an opening absorbs the delete and the balance never moves (#1530).
     */
    open suspend fun deleteWithBalanceShift(transaction: TransactionEntity, write: suspend () -> Unit) {
        database.withTransaction {
            pinManualOpenings(transaction)
            write()
            applyDeleteBalanceShift(transaction)
        }
    }

    /**
     * What to refund when [dup], an automatically found duplicate, is removed (#1538):
     * [dup] itself, a copy naming only the transfer legs to revert, or null for nothing.
     * A standalone transfer read from an SMS moved only the SMS's own account, and only when
     * it names that account as a leg (#1688), so its manual legs (recomputed from rows) are
     * reverted, plus that own leg while the duplicate is still in its balance.
     * ponytail: a duplicate the user hand-edited as a transfer (type or amount) keeps that
     * edit's effect on SMS accounts, exactly as before #1538, until the next bank-stated
     * balance re-anchors them. Undoing it needs the net of its correction rows, not its amount.
     */
    suspend fun duplicateToRefund(dup: TransactionEntity): TransactionEntity? {
        if (dup.transactionType != TransactionType.TRANSFER || dup.isPairedTransferLeg ||
            (dup.fromAccount == null && dup.toAccount == null)
        ) {
            return dup.takeIf { duplicateStillInBalance(dup) }
        }
        // One booked before #1688 never moved its account: its own row only repeats the one before.
        val ownLeg = dup.accountNumber?.takeIf { duplicateStillInBalance(dup) && ownRowMoved(dup) }
        val from = dup.fromAccount?.takeIf { it == ownLeg || isManualLeg(dup.fromBankName, it) }
        val to = dup.toAccount?.takeIf { it == ownLeg || isManualLeg(dup.toBankName, it) }
        return if (from == null && to == null) null else dup.copy(fromAccount = from, toAccount = to)
    }

    /** Whether [dup]'s own balance row (the oldest, as [ownBalanceRow] picks it) differs from the row before it. */
    private suspend fun ownRowMoved(dup: TransactionEntity): Boolean {
        val bank = dup.bankName ?: return false
        val acct = dup.accountNumber ?: return false
        val own = ownBalanceRow(bank, acct, dup.id) ?: return false
        val history = accountBalanceDao.getBalanceHistoryForAccount(bank, own.accountLast4)
            .sortedWith(compareBy<AccountBalanceEntity> { it.timestamp }.thenBy { it.id })
        val i = history.indexOfFirst { it.id == own.id }
        if (i < 0) return false
        val before = history.getOrNull(i - 1)?.balance ?: BigDecimal.ZERO
        return history[i].balance.compareTo(before) != 0
    }

    /** A transfer leg often names no bank; the shift finds it by last four, so judge that account. */
    private suspend fun isManualLeg(bankName: String?, acct: String): Boolean {
        val bank = bankName ?: accountBalanceDao.getLatestBalanceByLast4(acct)?.bankName ?: return false
        return isManualAccount(bank, acct)
    }

    /**
     * Whether [dup] still sits in its account's latest balance. Manual accounts are
     * recomputed, so always. An SMS account's row for it counts only if derived (its SMS
     * stated no balance) and every row after it is derived too, by
     * [AccountBalanceDao.getBalanceRowsAfter]'s rule: a bank-stated balance re-anchored
     * the account. Read before the duplicate's rows are dropped.
     */
    private suspend fun duplicateStillInBalance(dup: TransactionEntity): Boolean {
        val bank = dup.bankName
        val acct = dup.accountNumber
        if (bank == null || acct == null || isManualAccount(bank, acct)) return true
        if (dup.balanceAfter != null) return false
        // The oldest own row: the walk of a delete starts there. On a debit card's linked account for its spend.
        val own = ownBalanceRow(bank, acct, dup.id) ?: return false
        val history = accountBalanceDao.getBalanceHistoryForAccount(bank, own.accountLast4)
        // A later row can share the duplicate's timestamp.
        val later = history.filter {
            it.timestamp > own.timestamp || (it.timestamp == own.timestamp && it.id > own.id)
        }.mapTo(HashSet()) { it.id }
        return accountBalanceDao.getBalanceRowsAfter(bank, own.accountLast4, own.timestamp.minusSeconds(1), null)
            .filter { it.id in later }.all { it.derived }
    }

    /** Restore twin of [deleteWithBalanceShift]: pin before the row reappears in the sums. */
    open suspend fun restoreWithBalanceShift(transaction: TransactionEntity, write: suspend () -> Unit) {
        database.withTransaction {
            pinManualOpenings(transaction)
            write()
            applyRestoreBalanceShift(transaction)
        }
    }

    /**
     * Adjusts running account balances when [transaction] is deleted
     * across manual, credit-card, SMS-tracked, and transfer accounts.
     */
    open suspend fun applyDeleteBalanceShift(transaction: TransactionEntity) {
        val bank = transaction.bankName
        val acct = transaction.accountNumber
        if (bank != null && acct != null) {
            ensureManualOpening(bank, acct)
        }
        applyTransactionBalanceShift(
            original = transaction,
            updated = null
        )
        if (bank != null && acct != null) {
            recomputeManualBalance(bank, acct)
        }
    }

    /**
     * Adjusts running account balances when [transaction] is restored / undeleted.
     */
    open suspend fun applyRestoreBalanceShift(transaction: TransactionEntity) {
        val bank = transaction.bankName
        val acct = transaction.accountNumber
        if (bank != null && acct != null) {
            ensureManualOpening(bank, acct)
        }
        applyTransactionBalanceShift(
            original = null,
            updated = transaction
        )
        if (bank != null && acct != null) {
            recomputeManualBalance(bank, acct)
        }
    }

    /**
     * The (bankName, accountLast4) pair a transaction's balance effect lands on, or
     * null when there is nothing to shift (no account, or a standalone TRANSFER —
     * whose effects travel through its legs instead). A paired leg moves only this account.
     */
    private fun singleAccountKey(txn: TransactionEntity?): Pair<String, String>? {
        if (txn == null || (txn.transactionType == TransactionType.TRANSFER && !txn.isPairedTransferLeg)) return null
        val bank = txn.bankName ?: return null
        val acct = txn.accountNumber ?: return null
        return bank to acct
    }

    /**
     * Applies (or, with [revert], undoes) a non-TRANSFER transaction's effect on
     * its account as a delta off the latest row. Skips manual accounts (derived
     * balance — callers recompute) and accounts with no balance row (no anchor).
     */
    private suspend fun shiftSingleAccount(
        key: Pair<String, String>,
        type: TransactionType,
        amount: BigDecimal,
        revert: Boolean,
        transactionId: Long?,
        txn: TransactionEntity,
        nowRowIfNoOwnRow: Boolean = false
    ) {
        val (bank, acct) = key
        if (isManualAccount(bank, acct)) return
        val own = ownBalanceRow(bank, acct, txn.id)
        if (own != null) {
            var effect = effectOn(own, txn) { BalanceCalculator.signedBalanceEffect(own.isLiability, type, amount) }
            if (revert) effect = effect.negate()
            shiftRowAndDerivedAfter(own, effect)
            return
        }
        if (!nowRowIfNoOwnRow) return
        val latest = getLatestBalance(bank, acct) ?: return
        if (!takesNewAmount(latest, txn.currency)) return
        var effect = BalanceCalculator.signedBalanceEffect(latest.isLiability, type, amount)
        if (revert) effect = effect.negate()
        if (effect.signum() == 0) return
        // A payment read from a message goes in at its own time, so a balance the bank stated
        // since, which already counts it, is left alone (#801). Before the account's first
        // known balance there is nothing for it to move.
        if (txn.smsBody != null) {
            if (accountBalanceDao.getBalanceAtOrBefore(bank, acct, txn.dateTime) == null &&
                accountBalanceDao.getBalanceRowsAfterPage(bank, acct, txn.dateTime, null, 1).firstOrNull()?.derived == false
            ) return
            insertEffectAt(bank, acct, txn.dateTime, transactionId) { effect }
            return
        }
        insertBalanceDelta(bank, acct, effect, LocalDateTime.now(), transactionId)
    }

    /**
     * The row that carries [transactionId]'s effect on an account: its oldest balance
     * row there, or null if it never reached this account's rows (then nothing of it
     * is in the balance to take back). Found whatever the transaction's currency now
     * is: an edit may have changed it since the row was written. A debit card's spend
     * names the card but wrote its row on the linked account, so that row counts (#1784).
     */
    private suspend fun ownBalanceRow(bankName: String, accountLast4: String, transactionId: Long): AccountBalanceEntity? =
        accountBalanceDao.getOwnBalanceRow(bankName, accountLast4, transactionId)
            ?: accountBalanceDao.getOwnBalanceRowViaDebitCard(bankName, accountLast4, transactionId)

    /**
     * What [txn] did to [own]'s account, taken from [effect]: nothing for a row the
     * bank stated the balance of (the bank's figure wins, so it is never rewritten),
     * and nothing for an amount in another currency than the account's (see
     * [BalanceCalculator.balanceAfter] and [applyTransactionToBalance]: both keep the
     * balance, never summing across currencies). A hand-added row an earlier build put on
     * the balance in another currency stays there until the bank next states the balance.
     */
    private fun effectOn(own: AccountBalanceEntity, txn: TransactionEntity, effect: () -> BigDecimal): BigDecimal = when {
        own.smsSource != null && (txn.balanceAfter != null || txn.currency != own.currency) -> BigDecimal.ZERO
        own.smsSource == null && !holds(own, txn.currency) -> BigDecimal.ZERO
        else -> effect()
    }

    /**
     * Whether a new amount in [currency] goes on [row]'s account. An account the bank's SMS
     * ever wrote to goes by the resolved currency only, as its stored one may be a stale
     * default. One with no SMS rows was made by hand (a card or loan), so the stored
     * currency is the one the user chose, whatever the latest row's source type says.
     */
    private suspend fun takesNewAmount(row: AccountBalanceEntity, currency: String): Boolean =
        currency == accountCurrency(row) ||
            (currency == row.currency && accountBalanceDao.countSmsSourcedBalances(row.bankName, row.accountLast4) == 0)

    /** The currency [row]'s account holds: resolved, as an SMS account at a non-INR bank may still store the INR default. */
    private fun accountCurrency(row: AccountBalanceEntity): String =
        row.resolvedCurrency

    /**
     * Whether a hand-entered amount in [currency] is in [row]'s account's currency: the
     * resolved one, or the stored one, which is what the form offered for the account.
     * Resolved as before currency_chosen: a purchase booked on that reading comes back off
     * when deleted or edited, while [takesNewAmount] keeps new bookings to the chosen one.
     */
    private fun holds(row: AccountBalanceEntity, currency: String): Boolean =
        currency == row.currency || currency == bookedCurrency(row)

    /** [row]'s currency as resolved before the user's pick was recorded (#1865). */
    private fun bookedCurrency(row: AccountBalanceEntity): String =
        CurrencyFormatter.resolveAccountCurrency(row.sourceType, row.currency, row.bankName, currencyChosen = false)

    /**
     * Moves [row] and the derived rows after it by [delta], up to the next bank-stated
     * balance, so a bank-stated balance after the change is never touched. On a card
     * or loan, [row]'s own limit stays (it belongs to the account), and later rows
     * follow it as a back-dated insert does (see [shiftDerivedRowsAfter]): one that
     * copied the limit keeps it, one whose limit came from a stated available moves
     * with the owed, so deleting what an insert added returns every row.
     */
    private suspend fun shiftRowAndDerivedAfter(row: AccountBalanceEntity, delta: BigDecimal) {
        if (delta.signum() == 0) return
        accountBalanceDao.updateBalanceById(row.id, row.balance + delta)
        shiftDerivedRowsAfter(
            row.bankName, row.accountLast4, row.timestamp, delta, null,
            limits = if (row.isLiability) row.creditLimit to row.creditLimit else null
        )
    }

    /**
     * Applies (or, with [revert], undoes) one TRANSFER leg's effect. Resolved by
     * bank and suffix when recorded, with a legacy suffix fallback. Manual
     * leg accounts are re-derived instead of getting a delta row (their MANUAL
     * row would fight it); an account with no anchor yet stays untouched, in
     * line with the rest of this class. Credit-card legs flip sign — money
     * arriving at a card pays down outstanding.
     */
    private suspend fun shiftTransferLeg(
        accountLast4: String?,
        incoming: Boolean,
        revert: Boolean,
        amount: BigDecimal,
        transactionId: Long?,
        bankName: String?,
        txn: TransactionEntity,
        nowRowIfNoOwnRow: Boolean = false
    ) {
        if (accountLast4 == null) return
        // A side with no bank (a parsed SMS) that is the row's own account is that bank's
        // account, as [TransferRows.transferSign] reads it: another bank may share the last 4.
        val bank = bankName ?: txn.bankName?.takeIf { txn.accountNumber == accountLast4 }
        val atBank = bank?.let { accountBalanceDao.getLatestBalance(it, accountLast4) }
        val latest = atBank
            ?: (if (bankName == null) accountBalanceDao.getLatestBalanceByLast4(accountLast4) else null)
        if (latest != null && isManualAccount(latest.bankName, latest.accountLast4)) {
            ensureManualOpening(latest.bankName, latest.accountLast4)
            recomputeManualBalance(latest.bankName, latest.accountLast4)
            return
        }
        // A linked debit card may have no row of its own: what it spent is on its account's.
        val own = if (latest != null) ownBalanceRow(latest.bankName, latest.accountLast4, txn.id)
        else bank?.let { ownBalanceRow(it, accountLast4, txn.id) }
        if (own != null) {
            // A row with no SMS text (a manual transfer's, or a transfer SMS's far leg) never
            // takes an amount in another currency than the one it was booked in: an edit to
            // one moves nothing, nor does undoing it. A far leg is booked in the account's
            // resolved currency (SmsTransferLinker); a manual transfer when the stored one
            // matches, which on a non-INR bank's SMS account can still be the INR default.
            if (own.smsSource == null) {
                val booked = if (txn.smsBody != null) txn.currency == own.resolvedCurrency || txn.currency == bookedCurrency(own)
                else holds(own, txn.currency)
                if (!booked) return
            }
            var effect = effectOn(own, txn) { BalanceCalculator.transferLegEffect(own.isLiability, incoming, amount) }
            if (revert) effect = effect.negate()
            shiftRowAndDerivedAfter(own, effect)
            return
        }
        if (latest == null || !nowRowIfNoOwnRow) return
        // A message's side found by its last 4 alone (a parsed SMS or statement line that
        // named no bank) never moves an SMS account: the last 4 may be another bank's
        // account, or someone else's. Only a manual account keeps that lookup, above, as
        // its balance is summed by last 4; a row an earlier build wrote is still undone.
        if (atBank == null && txn.smsBody != null) return
        // An amount in another currency than the account's never moves it (never sum
        // across currencies). With no row of its own there, a later undo moves nothing too.
        // Resolved, as an SMS account at a non-INR bank may still store the INR default.
        if (!takesNewAmount(latest, txn.currency)) return
        var effect = BalanceCalculator.transferLegEffect(latest.isLiability, incoming, amount)
        if (revert) effect = effect.negate()
        if (effect.signum() == 0) return
        accountBalanceDao.insertBalance(
            latest.copy(
                id = 0,
                balance = latest.balance + effect,
                timestamp = LocalDateTime.now(),
                transactionId = transactionId,
                sourceType = "TRANSACTION",
                smsSource = null
            )
        )
    }

    /**
     * Inserts a signed delta snapshot off an account's latest balance row,
     * resolved by (bankName, last4) so an effect can't be misattributed to a
     * *different* account that merely shares the same last4 (e.g. Kotak ••9999
     * vs HDFC ••9999). No-op if that account has no balance row yet.
     */
    private suspend fun insertBalanceDelta(
        bankName: String,
        accountLast4: String,
        delta: BigDecimal,
        timestamp: LocalDateTime,
        transactionId: Long?
    ) {
        val latest = accountBalanceDao.getLatestBalance(bankName, accountLast4) ?: return
        accountBalanceDao.insertBalance(
            latest.copy(
                id = 0,
                balance = latest.balance + delta,
                timestamp = timestamp,
                transactionId = transactionId,
                sourceType = "TRANSACTION",
                smsSource = null
            )
        )
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Manual / cash account balance = opening + Σ(its transactions).
    //
    // SMS-tracked accounts get their balance from the bank (each SMS reports the
    // real figure), so these helpers only ever touch accounts the app recognises
    // as manual. A manual account stores a stable OPENING row (at an early
    // timestamp, so it never wins "latest by timestamp") plus a single MANUAL row
    // that [recomputeManualBalance] keeps equal to opening + Σ(transactions).
    // Because the balance is *derived*, retroactive changes — back-dated adds,
    // deletes, edits — are handled by simply recomputing. (#469 / #470)
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * An account is "manual" if it has an OPENING anchor, or (for accounts created
     * before this model existed) its latest balance row is user-entered (MANUAL).
     * SMS-tracked accounts never match.
     */
    suspend fun isManualAccount(bankName: String, accountLast4: String): Boolean {
        val opening = accountBalanceDao.getOpeningRow(bankName, accountLast4)
        return isManualLedger(opening, opening ?: accountBalanceDao.getLatestBalance(bankName, accountLast4)) {
            accountBalanceDao.countSmsSourcedBalances(bankName, accountLast4) > 0
        }
    }

    /**
     * Σ of an account's transactions, signed the way balances move. Direct transactions
     * (assigned via `account_number`): INCOME +, everything else −. TRANSFERs are handled
     * separately by their `from_account`/`to_account` (money in when this account is the
     * destination, out when it's the source) and excluded from the direct sum so they're
     * never double-counted — a transfer *into* a manual account would otherwise be dropped.
     * Only rows in the account's [currency] count: the sum doesn't convert, so a $10 row
     * would otherwise come off a ₹ balance as ₹10.
     */
    private suspend fun signedTransactionSum(
        bankName: String,
        accountLast4: String,
        currency: String,
        after: LocalDateTime? = null
    ): BigDecimal = signedAccountSum(
        bankName,
        accountLast4,
        direct = transactionDao.getTransactionsForAccountStrict(bankName, accountLast4),
        transfers = transactionDao.getTransfersForAccount(accountLast4)
    ) { it.currency == currency && (after == null || it.dateTime > after) }

    /**
     * The account's balance at [end], as well as the ledger knows it (#13). A
     * manual account's balance is derived, so it's today's figure minus every
     * transaction after [end]; any other account's is its last recorded balance
     * at or before [end] (null when it has none that early).
     */
    suspend fun balanceAsOf(bankName: String, accountLast4: String, end: LocalDateTime): BigDecimal? {
        val latest = accountBalanceDao.getLatestBalance(bankName, accountLast4) ?: return null
        if (isManualAccount(bankName, accountLast4)) {
            return latest.balance - signedTransactionSum(bankName, accountLast4, latest.currency, after = end)
        }
        return accountBalanceDao.getBalanceHistoryForAccount(bankName, accountLast4) // newest first
            .firstOrNull { it.timestamp <= end && it.sourceType != SOURCE_OPENING }
            ?.balance
    }

    /**
     * "Update balance" for a non-card account: the user's figure becomes the
     * current balance. A manual account back-solves its opening so later
     * transactions still adjust from there; an SMS-tracked one gets a MANUAL
     * snapshot that a rescan won't purge.
     */
    suspend fun setCurrentBalance(
        bankName: String,
        accountLast4: String,
        newBalance: BigDecimal,
        // When the figure was true (a statement's end); a manual account's row is always "now".
        at: LocalDateTime = LocalDateTime.now()
    ) {
        if (isManualAccount(bankName, accountLast4)) {
            setManualCurrentBalance(bankName, accountLast4, newBalance)
            return
        }
        val latestBalance = getLatestBalance(bankName, accountLast4)
        insertBalance(
            AccountBalanceEntity(
                bankName = bankName,
                accountLast4 = accountLast4,
                balance = newBalance,
                creditLimit = latestBalance?.creditLimit,
                isCreditCard = latestBalance?.isCreditCard ?: false,
                // Reinserted rows are stamped MANUAL (so a rescan won't purge a
                // user-edited balance), but that makes resolveAccountCurrency trust
                // the stored value. Resolve it first so an SMS-tracked non-INR
                // account keeps its parser currency instead of flipping to the
                // stored INR default. See [CurrencyFormatter.resolveAccountCurrency].
                currency = CurrencyFormatter.resolveAccountCurrency(
                    sourceType = latestBalance?.sourceType,
                    storedCurrency = latestBalance?.currency ?: "INR",
                    bankName = bankName,
                    currencyChosen = latestBalance?.currencyChosen == true
                ),
                accountType = latestBalance?.accountType,
                profileId = latestBalance?.profileId ?: ProfileEntity.PERSONAL_ID,
                alias = latestBalance?.alias,
                lowBalanceThreshold = latestBalance?.lowBalanceThreshold,
                sourceType = SOURCE_MANUAL,
                timestamp = at
            ).withAccountFieldsOf(latestBalance)
        )
    }

    /** One-shot account list; see [AccountBalanceDao.getAllLatestBalancesOnce]. */
    suspend fun getAllLatestBalancesOnce(): List<AccountBalanceEntity> =
        accountBalanceDao.getAllLatestBalancesOnce()

    /**
     * [getAllLatestBalancesOnce] with the account a linked debit card made for itself too: for a
     * rebuild, which puts back what it wipes whether or not the account is listed.
     */
    suspend fun getEveryLatestBalanceOnce(): List<AccountBalanceEntity> =
        accountBalanceDao.getEveryLatestBalanceOnce()

    /**
     * Drops the balance rows the app *derived* from transactions, after those
     * transactions have been deleted wholesale.
     *
     * [insertBalanceDelta] snapshots a signed delta row (`sourceType`
     * "TRANSACTION", `smsSource` null) every time a transaction lands on an
     * SMS-tracked account — and on a manual credit card, which
     * [recomputeManualBalance] can't own because its sum is income-positive and
     * would invert a card's outstanding figure. Once the transactions are gone
     * those rows are orphans that still hold the account's displayed balance at
     * a total for history that no longer exists.
     *
     * Rows carrying an `sms_source` are left alone: those are balances the bank
     * itself reported, not something computed from the local history, so
     * clearing the history shouldn't rewrite them.
     *
     * @return the number of orphaned rows removed.
     */
    suspend fun deleteTransactionDerivedBalances(): Int =
        accountBalanceDao.deleteTransactionDerivedBalances()

    /**
     * Before an edit is written: pin the OPENING anchor of every manual account
     * each version moves (see [accountsOf]), from the PRE-update
     * snapshot. Pinned after the update, an opening would absorb the edit and the
     * balance would never move (#913). No-op for SMS accounts.
     */
    suspend fun pinManualOpenings(vararg transactions: TransactionEntity?) {
        transactions.filterNotNull().flatMap { accountsOf(it) }.distinct()
            .forEach { (bank, acct) -> ensureManualOpening(bank, acct) }
    }

    /**
     * After [transactions] are inserted (pin with [pinManualOpenings] before):
     * re-derives every manual account they move (see [accountsOf]), once each.
     */
    suspend fun recomputeManualBalances(transactions: Collection<TransactionEntity>) {
        transactions.flatMap { accountsOf(it) }.distinct()
            .forEach { (bank, acct) -> recomputeManualBalance(bank, acct) }
    }

    /**
     * The accounts [t] moves, as [signedTransactionSum] counts it: a transfer
     * its named legs (a marked pair's leg, its own account), anything else its
     * own account. A legacy leg with no bank is found by its last 4, as
     * [shiftTransferLeg] finds it.
     */
    private suspend fun accountsOf(t: TransactionEntity): List<Pair<String, String>> =
        if (t.transactionType == TransactionType.TRANSFER && !t.isPairedTransferLeg) {
            listOf(t.fromBankName to t.fromAccount, t.toBankName to t.toAccount)
        } else {
            listOf(t.bankName to t.accountNumber)
        }.mapNotNull { (bank, acct) ->
            when {
                acct == null -> null
                bank != null -> bank to acct
                else -> accountBalanceDao.getLatestBalanceByLast4(acct)?.let { it.bankName to it.accountLast4 }
            }
        }

    /**
     * After an edit replacing [original] with [updated] is written (call
     * [pinManualOpenings] before the write): shift SMS-account balances for any
     * type/amount/account/transfer-leg change (#636), then re-derive the own
     * manual account(s), whose balance [applyTransactionBalanceShift] skips.
     */
    suspend fun reflectTransactionEdit(original: TransactionEntity?, updated: TransactionEntity) {
        if (!editMovesBalances(original, updated)) return
        val oldBank = original?.bankName
        val oldAccount = original?.accountNumber
        val newBank = updated.bankName
        val newAccount = updated.accountNumber
        val accountChanged = oldBank != newBank || oldAccount != newAccount
        val balanceRelevantChange = original != null && balanceRelevantChange(original, updated)
        if (balanceRelevantChange) applyTransactionBalanceShift(original, updated)
        // Also covers amount/date edits on an unchanged manual account.
        if (newBank != null && newAccount != null) recomputeManualBalance(newBank, newAccount)
        if (accountChanged && oldBank != null && oldAccount != null) recomputeManualBalance(oldBank, oldAccount)
        // A manual account counts only rows in its currency, so a currency change moves a
        // transfer's legs too, which the shift above only reaches when something else changed.
        if (original != null && original.currency != updated.currency) recomputeManualBalances(listOf(original, updated))
    }

    /**
     * [reflectTransactionEdit] for a payment whose message named no account ([original]) and is
     * now on the one the user picked ([updated], #801). A balance the message stated is this
     * account's, so it is kept as the bank's figure. A hand-kept account's balance was typed in
     * after any payment older than the account itself, and already counts it.
     */
    suspend fun reflectAccountPicked(original: TransactionEntity, updated: TransactionEntity) = database.withTransaction {
        val bank = updated.bankName ?: return@withTransaction
        val acct = updated.accountNumber ?: return@withTransaction
        val latest = getLatestBalance(bank, acct) ?: return@withTransaction
        val opening = accountBalanceDao.getOpeningRow(bank, acct)
        val stated = updated.balanceAfter
        when {
            isManualAccount(bank, acct) ->
                if (opening != null && updated.dateTime < opening.timestamp) holdManualBalance(opening)
                else settleManualBalance(bank, acct, updated)
            stated != null && !latest.isLiability && bank == original.bankName && updated.currency == accountCurrency(latest) ->
                insertSmsTransactionBalance(bank, acct, updated.dateTime) {
                    latest.copy(
                        id = 0,
                        balance = stated,
                        timestamp = updated.dateTime,
                        transactionId = updated.id,
                        smsSource = updated.smsBody?.take(500),
                        sourceType = "TRANSACTION",
                        createdAt = LocalDateTime.now()
                    )
                }
            else -> reflectTransactionEdit(original, updated)
        }
    }

    /**
     * Ensures a manual account has an OPENING anchor, deriving it once so the
     * currently-displayed balance is preserved: opening = currentBalance − Σtxns.
     * No-op if an anchor already exists or the account has no balance row yet.
     */
    suspend fun ensureManualOpening(bankName: String, accountLast4: String) {
        if (accountBalanceDao.getOpeningRow(bankName, accountLast4) != null) return
        if (!isManualAccount(bankName, accountLast4)) return
        database.withTransaction {
            // Re-check inside the transaction in case a concurrent call just created it.
            if (accountBalanceDao.getOpeningRow(bankName, accountLast4) != null) return@withTransaction
            val latest = accountBalanceDao.getLatestBalance(bankName, accountLast4) ?: return@withTransaction
            val sum = signedTransactionSum(bankName, accountLast4, latest.currency)
            val earliest = accountBalanceDao.getEarliestBalanceTimestamp(bankName, accountLast4)
                ?: latest.timestamp
            accountBalanceDao.insertBalance(
                latest.copy(
                    id = 0,
                    balance = latest.balance - sum,
                    timestamp = earliest.minusNanos(1),  // strictly before all history → never "latest"
                    transactionId = null,
                    sourceType = SOURCE_OPENING,
                    smsSource = null
                )
            )
        }
    }

    /**
     * Recomputes a manual account's displayed balance as opening + Σ(transactions)
     * and writes it to the single MANUAL row (refreshed to "now" so it wins as the
     * latest). Safe to call after any add / edit / delete of the account's
     * transactions. No-op for non-manual accounts.
     */
    suspend fun recomputeManualBalance(bankName: String, accountLast4: String) {
        if (!isManualAccount(bankName, accountLast4)) return
        database.withTransaction {
            ensureManualOpening(bankName, accountLast4)
            val opening = accountBalanceDao.getOpeningRow(bankName, accountLast4) ?: return@withTransaction
            val current = opening.balance + signedTransactionSum(bankName, accountLast4, opening.currency)
            writeManualCurrentRow(bankName, accountLast4, opening, current)
        }
    }

    /**
     * True when the account is kept by hand and [smsCurrency] can't be its balance: the
     * account is a card or loan, or holds another currency. The caller must then not store
     * the SMS balance at all, or that row becomes the account's newest and replaces the
     * hand-kept figure with one in the wrong currency.
     */
    suspend fun manualAccountRejectsSmsBalance(bankName: String, accountLast4: String, smsCurrency: String): Boolean {
        val opening = accountBalanceDao.getOpeningRow(bankName, accountLast4) ?: return false
        // An investment's value is typed by the user: a same-named wallet's SMS balance isn't it (#1799).
        return opening.isLiability || opening.isInvestment || !opening.currency.equals(smsCurrency, ignoreCase = true)
    }

    /**
     * A wallet SMS stated [balance] (in [currency]) at [at] for an account the user also
     * keeps by hand. Re-anchors the manual balance to it (opening = balance − Σ own
     * transactions), so rows entered by hand afterwards count from what the wallet said,
     * not from the opening figure. The SMS's own transaction has no account number, so
     * the hand-kept sum never counts it; the stated balance already includes it.
     *
     * No-op for an account with no OPENING row (an SMS-only wallet stays SMS-only), for a
     * card or loan, for a balance in another currency than the account's, and for an SMS
     * no newer than the manual balance (false in all of these): an older message found by a rescan is not the
     * balance now, and neither is one from before the user last set the balance by hand.
     */
    suspend fun anchorManualBalanceToSms(
        bankName: String,
        accountLast4: String,
        balance: BigDecimal,
        currency: String,
        at: LocalDateTime
    ): Boolean =
        // One transaction: an account edit can't change the currency between the check and the write.
        database.withTransaction {
            val opening = accountBalanceDao.getOpeningRow(bankName, accountLast4) ?: return@withTransaction false
            if (opening.isLiability || opening.isInvestment || !opening.currency.equals(currency, ignoreCase = true)) return@withTransaction false
            val manual = accountBalanceDao.getManualCurrentRow(bankName, accountLast4)
            if (manual != null && !at.isAfter(manual.timestamp)) return@withTransaction false
            val sum = signedTransactionSum(bankName, accountLast4, opening.currency)
            accountBalanceDao.updateBalanceById(opening.id, balance - sum)
            // Dated just after the SMS, not "now": a scan that reads several past messages
            // must still accept the next, newer one. A nanosecond later so the row stays the
            // account's latest and doesn't share the SMS row's (bank, account, timestamp) key.
            writeManualCurrentRow(bankName, accountLast4, opening, balance, at.plusNanos(1))
            true
        }

    /**
     * Re-derives a manual account after [row], a message's payment, landed on it. A balance the
     * message stated is this account's when the row still carries it, and wins when it is newer
     * than the hand-kept figure. A payment older than a balance another of the account's messages
     * stated is already in that balance, so it changes nothing.
     */
    suspend fun settleManualBalance(bankName: String, accountLast4: String, row: TransactionEntity) = database.withTransaction {
        // Moved here by a rule or as cash from an ATM: the message was about another account.
        if (row.bankName != bankName || row.accountNumber != accountLast4) {
            recomputeManualBalance(bankName, accountLast4)
            return@withTransaction
        }
        if (!isManualAccount(bankName, accountLast4)) return@withTransaction
        val stated = row.balanceAfter
        if (stated != null && anchorManualBalanceToSms(bankName, accountLast4, stated, row.currency, row.dateTime)) return@withTransaction
        val opening = accountBalanceDao.getOpeningRow(bankName, accountLast4) ?: return@withTransaction
        val counted = !opening.isLiability && !opening.isInvestment &&
            transactionDao.getTransactionsForAccountStrict(bankName, accountLast4).any {
                it.balanceAfter != null && it.smsBody != null && it.currency == opening.currency &&
                    it.dateTime > row.dateTime && it.transactionHash != row.transactionHash
            }
        if (counted) {
            holdManualBalance(opening)
            return@withTransaction
        }
        // Dated by the payment, not "now": a scan reads past messages, and a newer one may
        // still state a balance.
        val latest = accountBalanceDao.getLatestBalance(bankName, accountLast4)?.timestamp
        val current = opening.balance + signedTransactionSum(bankName, accountLast4, opening.currency)
        writeManualCurrentRow(
            bankName, accountLast4, opening, current,
            listOfNotNull(latest, row.dateTime).max().plusNanos(1)
        )
    }

    /** Keeps the shown balance of [opening]'s manual account after a row it already counts was added. */
    private suspend fun holdManualBalance(opening: AccountBalanceEntity) {
        val shown = accountBalanceDao.getLatestBalance(opening.bankName, opening.accountLast4) ?: return
        val sum = signedTransactionSum(opening.bankName, opening.accountLast4, opening.currency)
        accountBalanceDao.updateBalanceById(opening.id, shown.balance - sum)
    }

    /**
     * "Update balance" for a manual account (option-b semantics): the user types
     * their *current* balance and we back-solve the opening (opening = target −
     * Σtxns) so future transactions still adjust from there.
     */
    suspend fun setManualCurrentBalance(bankName: String, accountLast4: String, target: BigDecimal) {
        if (!isManualAccount(bankName, accountLast4)) return
        database.withTransaction {
            ensureManualOpening(bankName, accountLast4)
            val opening = accountBalanceDao.getOpeningRow(bankName, accountLast4) ?: return@withTransaction
            val sum = signedTransactionSum(bankName, accountLast4, opening.currency)
            accountBalanceDao.updateBalanceById(opening.id, target - sum)
            // current = (target − sum) + sum = target — write it directly instead of
            // re-summing via recomputeManualBalance.
            writeManualCurrentRow(bankName, accountLast4, opening, target)
        }
    }

    /**
     * "Update value" on an investment account (#1799): what it's worth now and, when the user
     * corrected it, what was put in. The transfers recorded so far come off [invested], so the
     * next one adds to both figures and leaves the gain alone.
     */
    suspend fun updateInvestment(bankName: String, accountLast4: String, value: BigDecimal, invested: BigDecimal?) {
        database.withTransaction {
            setCurrentBalance(bankName, accountLast4, value)
            if (invested != null) getLatestBalance(bankName, accountLast4)?.let { setInvested(it, invested) }
        }
    }

    /** What was put into an investment [account], less what came out; null when it isn't known. (#1799) */
    suspend fun investedIn(account: AccountBalanceEntity): BigDecimal? =
        account.investedBase?.takeIf { account.isInvestment }?.let { it + transfersInto(account) }

    private suspend fun transfersInto(account: AccountBalanceEntity): BigDecimal = netTransfersInto(
        account.bankName, account.accountLast4, account.currency,
        transactionDao.getTransfersForAccount(account.accountLast4)
    )

    /** Only for an account kept by hand: one SMS move has no transfers to tell money in from gains. */
    private suspend fun setInvested(account: AccountBalanceEntity, invested: BigDecimal) {
        if (!isManualAccount(account.bankName, account.accountLast4)) return
        accountBalanceDao.setInvestedBase(account.bankName, account.accountLast4, invested - transfersInto(account))
    }

    /**
     * Atomically applies the account-edit dialog's currency + balance changes for a
     * manual account, so a failure can't leave the currency updated but the opening
     * un-back-solved (a stale balance until the next mutation). (Greptile #487)
     */
    suspend fun updateManualBalanceAndCurrency(
        bankName: String,
        accountLast4: String,
        currency: String,
        targetBalance: BigDecimal
    ) {
        database.withTransaction {
            val before = accountBalanceDao.getLatestBalance(bankName, accountLast4)
            accountBalanceDao.updateAccountCurrency(bankName, accountLast4, currency)
            setManualCurrentBalance(bankName, accountLast4, targetBalance)
            // What was put in is in the old currency: it can't be set against the new value.
            if (before?.investedBase != null && before.currency != currency) {
                getLatestBalance(bankName, accountLast4)?.let { setInvested(it, targetBalance) }
            }
            // Only transfers in the account's own currency count as invested: follow the new one.
            if (before != null && before.currency != currency) transactionDao.refreshCountsAsSpendingInto(bankName, accountLast4)
        }
    }

    /** Upserts the single MANUAL "current" row at `now` so it wins as the latest. */
    private suspend fun writeManualCurrentRow(
        bankName: String,
        accountLast4: String,
        opening: AccountBalanceEntity,
        current: BigDecimal,
        now: LocalDateTime = LocalDateTime.now()
    ) {
        val existing = accountBalanceDao.getManualCurrentRow(bankName, accountLast4)
        if (existing != null) {
            accountBalanceDao.updateBalanceAndTimestampById(existing.id, current, now)
        } else {
            accountBalanceDao.insertBalance(
                opening.copy(id = 0, balance = current, timestamp = now, sourceType = SOURCE_MANUAL)
            )
        }
        rearmLowBalanceAlert(bankName, accountLast4, current, opening.lowBalanceThreshold)
    }

    /**
     * Seeds a newly added manual account: an OPENING anchor plus its current MANUAL row
     * showing [currentBalance]. Entries may already exist for it (the account was deleted
     * and added again, or a CSV import came first), and the balance the user types is the
     * one after them, so opening = currentBalance − Σtxns, as [setManualCurrentBalance]
     * does. Storing the typed figure as the opening counted those entries twice at the
     * next change (#1805). [template] carries currency / accountType / alias / etc.
     * [invested] is what was put into an investment account so far (#1799), null for any other.
     */
    suspend fun seedManualAccount(
        template: AccountBalanceEntity,
        currentBalance: BigDecimal,
        invested: BigDecimal? = null
    ) {
        val now = LocalDateTime.now()
        database.withTransaction {
            val existing = signedTransactionSum(template.bankName, template.accountLast4, template.currency)
            accountBalanceDao.insertBalance(
                template.copy(
                    id = 0,
                    balance = currentBalance - existing,
                    timestamp = now.minusSeconds(1),
                    transactionId = null,
                    sourceType = SOURCE_OPENING,
                    smsSource = null
                )
            )
            accountBalanceDao.insertBalance(
                template.copy(
                    id = 0,
                    balance = currentBalance,
                    timestamp = now,
                    transactionId = null,
                    sourceType = SOURCE_MANUAL,
                    smsSource = null
                )
            )
            if (invested != null) setInvested(template, invested)
            // Added by hand, it may already be named by earlier transfers (a deleted account added again).
            if (template.isInvestment) transactionDao.refreshAllCountsAsSpending()
        }
    }
}

private fun balanceRelevantChange(original: TransactionEntity, updated: TransactionEntity) =
    original.bankName != updated.bankName ||
        original.accountNumber != updated.accountNumber ||
        original.transactionType != updated.transactionType ||
        original.amount.compareTo(updated.amount) != 0 ||
        original.currency != updated.currency ||
        original.fromBankName != updated.fromBankName ||
        original.toBankName != updated.toBankName ||
        original.fromAccount != updated.fromAccount ||
        original.toAccount != updated.toAccount

/**
 * True when [AccountBalanceRepository.reflectTransactionEdit] would shift or re-derive a
 * balance for this edit (it also reaches DataStore through the low-balance alert, so a
 * caller batching writes in one transaction must keep such an edit out of it). A
 * merchant/category-only edit moves no balance. Conservative: a new row ([original] null)
 * counts.
 */
fun editMovesBalances(original: TransactionEntity?, updated: TransactionEntity): Boolean =
    original == null ||
        balanceRelevantChange(original, updated) ||
        original.currency != updated.currency ||
        original.isDeleted != updated.isDeleted ||
        original.dateTime != updated.dateTime ||
        original.transferPairId != updated.transferPairId
