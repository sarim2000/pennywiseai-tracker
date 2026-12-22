@file:OptIn(ExperimentalCoroutinesApi::class)

package com.pennywiseai.tracker.data.repository

import kotlinx.coroutines.ExperimentalCoroutinesApi

import kotlinx.coroutines.flow.flatMapLatest
import com.pennywiseai.tracker.data.demo.DemoModeManager
import com.pennywiseai.tracker.data.demo.DemoDataStore

import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.dao.AccountBalanceDao
import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.trip.withTripGroup
import com.pennywiseai.tracker.domain.model.toDatabaseString
import com.pennywiseai.tracker.presentation.accounts.AccountType
import com.pennywiseai.tracker.utils.BalanceCalculator
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.isPairedTransferLeg
import com.pennywiseai.tracker.utils.ledgerType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.math.BigDecimal
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
open class AccountBalanceRepository @Inject constructor(
    private val accountBalanceDao: AccountBalanceDao,
    private val transactionDao: TransactionDao,
    private val database: PennyWiseDatabase,
    private val demoModeManager: DemoModeManager? = null,
    private val demoDataStore: DemoDataStore? = null
) {
    private fun <T> withDemoBranch(
        demoFlow: () -> Flow<T>,
        realFlow: () -> Flow<T>
    ): Flow<T> {
        val dmm = demoModeManager ?: return realFlow()
        return dmm.isDemoModeActive.flatMapLatest { isDemo ->
            if (isDemo && demoDataStore != null) demoFlow() else realFlow()
        }
    }
    companion object {
        const val SOURCE_OPENING = "OPENING"
        const val SOURCE_MANUAL = "MANUAL"
        private const val WALK_PAGE = 100
    }

    /** Runs [block] as one database transaction; the repositories it calls join it, and a throw rolls it all back. */
    suspend fun <T> inTransaction(block: suspend () -> T): T = database.withTransaction { block() }

    suspend fun insertBalance(balance: AccountBalanceEntity): Long {
        return accountBalanceDao.insertBalance(balance)
    }
    
    suspend fun getLatestBalance(bankName: String, accountLast4: String): AccountBalanceEntity? {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.accounts.value.firstOrNull {
                it.bankName == bankName && it.accountLast4 == accountLast4
            }
        }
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

    /**
     * Removes [transactionId]'s balance rows before its SMS is applied again,
     * taking back what each row changed from the derived rows after it, so
     * [insertSmsTransactionBalance] doesn't count it twice (#982).
     */
    suspend fun removeSmsTransactionBalances(transactionId: Long, rebuildStartedAt: LocalDateTime? = null) = database.withTransaction {
        // Newest first: taking back an older row moves the newer ones, which
        // would leave their figures in this list stale.
        for (row in accountBalanceDao.getBalancesForTransaction(transactionId).sortedByDescending { it.timestamp }) {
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

    /**
     * Resolves an account when only the last-4 digits are known — used by the
     * TRANSFER balance-update path where `from_account` / `to_account` only
     * persist the last4. See AccountBalanceDao.getLatestBalanceByLast4.
     */
    suspend fun getLatestBalanceByLast4(accountLast4: String): AccountBalanceEntity? {
        return accountBalanceDao.getLatestBalanceByLast4(accountLast4)
    }
    
    fun getLatestBalanceFlow(bankName: String, accountLast4: String): Flow<AccountBalanceEntity?> = withDemoBranch(
        demoFlow = {
            demoDataStore!!.accounts.map { list ->
                list.firstOrNull { it.bankName == bankName && it.accountLast4 == accountLast4 }
            }
        },
        realFlow = { accountBalanceDao.getLatestBalanceFlow(bankName, accountLast4) }
    )
    
    fun getAllLatestBalances(): Flow<List<AccountBalanceEntity>> = withDemoBranch(
        demoFlow = { demoDataStore!!.accounts },
        realFlow = { accountBalanceDao.getAllLatestBalances() }
    )
    
    /** (bankName, last4) of accounts with no real balance yet; see [BalanceCalculator.unanchoredAccounts]. */
    fun getUnanchoredAccounts(): Flow<Set<Pair<String, String>>> =
        accountBalanceDao.getBalanceSourceRows().map(BalanceCalculator::unanchoredAccounts)

    /**
     * Finds or creates a default "Cash" account with zero balance in [currency].
     */
    suspend fun ensureDefaultCashAccount(currency: String): AccountBalanceEntity {
        val existing = getAllLatestBalances().first().firstOrNull {
            it.accountType.equals("CASH", ignoreCase = true) || it.bankName.equals("Cash", ignoreCase = true)
        }
        if (existing != null) return existing

        val cashAccount = AccountBalanceEntity(
            bankName = "Cash",
            accountLast4 = "CASH",
            balance = BigDecimal.ZERO,
            accountType = "CASH",
            currency = currency,
            timestamp = LocalDateTime.now()
        )
        insertBalance(cashAccount)
        return cashAccount
    }

    fun getTotalBalance(): Flow<BigDecimal?> = withDemoBranch(
        demoFlow = {
            demoDataStore!!.accounts.map { list ->
                list.filter { !it.isCreditCard && it.accountType != "INVESTMENT" }
                    .map { it.balance }
                    .fold(BigDecimal.ZERO, BigDecimal::add)
            }
        },
        realFlow = { accountBalanceDao.getTotalBalance() }
    )
    
    fun getBalanceHistory(
        bankName: String,
        accountLast4: String,
        startDate: LocalDateTime,
        endDate: LocalDateTime
    ): Flow<List<AccountBalanceEntity>> {
        return accountBalanceDao.getBalanceHistory(bankName, accountLast4, startDate, endDate)
    }
    
    fun getAccountCount(): Flow<Int> {
        return accountBalanceDao.getAccountCount()
    }
    
    suspend fun deleteOldBalances(beforeDate: LocalDateTime): Int {
        return accountBalanceDao.deleteOldBalances(beforeDate)
    }
    
    suspend fun updateBalance(balance: AccountBalanceEntity) {
        accountBalanceDao.updateBalance(balance)
    }
    
    suspend fun deleteBalance(balance: AccountBalanceEntity) {
        accountBalanceDao.deleteBalance(balance)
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

    fun getBalancesFromDate(startDate: LocalDateTime): Flow<List<AccountBalanceEntity>> {
        return accountBalanceDao.getBalancesFromDate(startDate)
    }

    suspend fun deleteAccount(bankName: String, accountLast4: String): Int {
        return accountBalanceDao.deleteAccount(bankName, accountLast4)
    }

    suspend fun updateAccountBankName(oldBankName: String, accountLast4: String, newBankName: String): Int {
        return database.withTransaction {
            val ids = transactionDao.getAccountTransferLegRefIds(oldBankName, accountLast4)
            val now = LocalDateTime.now()
            for (batch in ids.chunked(500)) {
                transactionDao.retargetTransferLegRefs(batch, oldBankName, newBankName, accountLast4, accountLast4, now)
            }
            transactionDao.mergeAccountTransactions(oldBankName, accountLast4, newBankName, accountLast4, now)
            accountBalanceDao.updateAccountBankName(oldBankName, accountLast4, newBankName)
        }
    }

    suspend fun updateStatementDay(bankName: String, accountLast4: String, statementDay: Int?): Int {
        return accountBalanceDao.updateStatementDay(bankName, accountLast4, statementDay)
    }

    suspend fun deleteAllBalances() {
        accountBalanceDao.deleteAllBalances()
    }

    /** See [AccountBalanceDao.deleteRebuildableBalances]. */
    suspend fun deleteRebuildableBalances() {
        accountBalanceDao.deleteRebuildableBalances()
    }

    suspend fun setAccountProfile(bankName: String, accountLast4: String, profileId: Long): Int {
        return accountBalanceDao.setAccountProfile(bankName, accountLast4, profileId)
    }

    suspend fun setAccountAlias(bankName: String, accountLast4: String, alias: String?): Int {
        return accountBalanceDao.setAccountAlias(bankName, accountLast4, alias)
    }

    /**
     * Changes an account's type on all of its balance rows, like alias/profile (#792).
     * `is_credit_card` follows the type so the card-only paths (credit limit,
     * Credit Cards section) switch with it. Balance figures and transactions are
     * not touched: only how the balance is counted from now on changes.
     */
    suspend fun setAccountType(bankName: String, accountLast4: String, type: AccountType): Int =
        accountBalanceDao.updateAccountType(
            bankName, accountLast4, type.toDatabaseString(), isCreditCard = type == AccountType.CREDIT
        )

    /**
     * Puts [snapshot]'s type and card flag back on the account's rows that lost
     * them, e.g. rows a force resync rebuilt from balance-only SMS (#792). Only
     * untyped rows are touched, so a type the user set after the snapshot (an
     * edit made while the resync ran re-tags every row) is never undone. No-op
     * for an untyped snapshot.
     */
    suspend fun restoreAccountType(snapshot: AccountBalanceEntity): Int {
        val type = snapshot.accountType ?: return 0
        return accountBalanceDao.fillMissingAccountType(snapshot.bankName, snapshot.accountLast4, type, snapshot.isCreditCard)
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
        return accountBalanceDao.setLowBalanceThreshold(bankName, accountLast4, threshold)
    }

    suspend fun updateAccountCurrency(bankName: String, accountLast4: String, currency: String): Int {
        return accountBalanceDao.updateAccountCurrency(bankName, accountLast4, currency)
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
     * no row on (an account move, a conversion to a transfer) still writes a signed
     * row stamped now, the latest figure being all it has to go on (#636).
     */
    open suspend fun applyTransactionBalanceShift(
        original: TransactionEntity?,
        updated: TransactionEntity?,
        bypassDemo: Boolean = false
    ) {
        if (!bypassDemo && demoModeManager?.isDemoActive == true) return
        val effectiveOriginal = original?.takeIf { it.duplicateOfId == null }
        val effectiveUpdated = updated?.takeIf { it.duplicateOfId == null }
        if (effectiveOriginal == null && effectiveUpdated == null) return
        database.withTransaction {
            val origKey = singleAccountKey(effectiveOriginal)
            val updKey = singleAccountKey(effectiveUpdated)

            // Same-account non-transfer edit: the net moves the transaction's own row
            // and the derived rows after it, up to the next bank-stated balance.
            if (origKey != null && origKey == updKey) {
                val (bank, acct) = origKey
                if (!isManualAccount(bank, acct)) {
                    val own = ownBalanceRow(bank, acct, effectiveUpdated!!.id)
                    if (own != null) {
                        // Each side in its own currency: never one amount minus the other's.
                        val net = effectOn(own, effectiveUpdated) {
                            BalanceCalculator.signedBalanceEffect(own.isLiability, effectiveUpdated.ledgerType(), effectiveUpdated.amount)
                        } - effectOn(own, effectiveOriginal!!) {
                            BalanceCalculator.signedBalanceEffect(own.isLiability, effectiveOriginal.ledgerType(), effectiveOriginal.amount)
                        }
                        shiftRowAndDerivedAfter(own, net)
                    }
                }
                return@withTransaction
            }

            if (effectiveOriginal != null) {
                if (effectiveOriginal.transactionType == TransactionType.TRANSFER && !effectiveOriginal.isPairedTransferLeg) {
                    shiftTransferLeg(effectiveOriginal.fromAccount, incoming = false, revert = true,
                        effectiveOriginal.amount, effectiveUpdated?.id, effectiveOriginal.fromBankName, effectiveOriginal)
                    shiftTransferLeg(effectiveOriginal.toAccount, incoming = true, revert = true,
                        effectiveOriginal.amount, effectiveUpdated?.id, effectiveOriginal.toBankName, effectiveOriginal)
                } else if (origKey != null) {
                    shiftSingleAccount(origKey, effectiveOriginal.ledgerType(), effectiveOriginal.amount,
                        revert = true, effectiveUpdated?.id, effectiveOriginal)
                }
            }
            if (effectiveUpdated != null) {
                if (effectiveUpdated.transactionType == TransactionType.TRANSFER && !effectiveUpdated.isPairedTransferLeg) {
                    // A side the transfer already named keeps to its own row: one it never moved
                    // (an SMS transfer's other account, booked by its own SMS) gets no row now.
                    val wasTransfer = effectiveOriginal != null &&
                        effectiveOriginal.transactionType == TransactionType.TRANSFER && !effectiveOriginal.isPairedTransferLeg
                    // A bankless side that is the row's own account is at the row's own bank.
                    fun at(t: TransactionEntity, acct: String?, bank: String?) =
                        acct to (bank ?: t.bankName?.takeIf { t.accountNumber == acct })
                    val newFrom = !wasTransfer || at(effectiveOriginal, effectiveOriginal.fromAccount, effectiveOriginal.fromBankName) !=
                        at(effectiveUpdated, effectiveUpdated.fromAccount, effectiveUpdated.fromBankName)
                    val newTo = !wasTransfer || at(effectiveOriginal, effectiveOriginal.toAccount, effectiveOriginal.toBankName) !=
                        at(effectiveUpdated, effectiveUpdated.toAccount, effectiveUpdated.toBankName)
                    shiftTransferLeg(effectiveUpdated.fromAccount, incoming = false, revert = false,
                        effectiveUpdated.amount, effectiveUpdated.id, effectiveUpdated.fromBankName, effectiveUpdated, effectiveOriginal != null && newFrom)
                    shiftTransferLeg(effectiveUpdated.toAccount, incoming = true, revert = false,
                        effectiveUpdated.amount, effectiveUpdated.id, effectiveUpdated.toBankName, effectiveUpdated, effectiveOriginal != null && newTo)
                } else if (updKey != null) {
                    shiftSingleAccount(updKey, effectiveUpdated.ledgerType(), effectiveUpdated.amount,
                        revert = false, effectiveUpdated.id, effectiveUpdated, effectiveOriginal != null)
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
     * balance rule.
     */
    suspend fun applyTransactionToBalance(
        bankName: String,
        accountLast4: String,
        amount: BigDecimal,
        type: TransactionType,
        transactionId: Long
    ) {
        if (isManualAccount(bankName, accountLast4)) {
            recomputeManualBalance(bankName, accountLast4)
            return
        }
        val currentAccount = getLatestBalance(bankName, accountLast4) ?: return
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
        val row = if (joinTrip) transactionDao.withTripGroup(listOf(transaction)).single() else transaction
        val rowId = transactionDao.insertTransaction(row)
        if (joinTrip && rowId != -1L && row.groupId != null) transactionDao.clearDanglingGroup(rowId)
        if (rowId != -1L && bankName != null && accountLast4 != null) {
            applyTransactionToBalance(
                bankName = bankName,
                accountLast4 = accountLast4,
                amount = transaction.amount,
                type = transaction.transactionType,
                transactionId = rowId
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
    open suspend fun deleteWithBalanceShift(
        transaction: TransactionEntity,
        bypassDemo: Boolean = false,
        write: suspend () -> Unit
    ) {
        database.withTransaction {
            if (transaction.duplicateOfId == null && (bypassDemo || demoModeManager?.isDemoActive != true)) {
                pinManualOpenings(transaction)
            }
            write()
            applyDeleteBalanceShift(transaction, bypassDemo = bypassDemo)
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
        val history = accountBalanceDao.getBalanceHistoryForAccount(bank, acct)
            .sortedWith(compareBy<AccountBalanceEntity> { it.timestamp }.thenBy { it.id })
        val i = history.indexOfFirst { it.transactionId == dup.id }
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
    open suspend fun applyDeleteBalanceShift(transaction: TransactionEntity, bypassDemo: Boolean) {
        if (!bypassDemo && demoModeManager?.isDemoActive == true) return
        applyDeleteBalanceShift(transaction)
    }

    open suspend fun applyDeleteBalanceShift(transaction: TransactionEntity) {
        if (transaction.duplicateOfId != null) return
        val bank = transaction.bankName
        val acct = transaction.accountNumber
        if (bank != null && acct != null) {
            ensureManualOpening(bank, acct)
        }
        applyTransactionBalanceShift(
            original = transaction,
            updated = null,
            bypassDemo = false
        )
        if (bank != null && acct != null) {
            recomputeManualBalance(bank, acct)
        }
    }

    /**
     * Adjusts running account balances when [transaction] is restored / undeleted.
     */
    open suspend fun applyRestoreBalanceShift(transaction: TransactionEntity) {
        if (transaction.duplicateOfId != null) return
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
        var effect = BalanceCalculator.signedBalanceEffect(latest.isLiability, type, amount)
        if (revert) effect = effect.negate()
        if (effect.signum() == 0) return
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
     * and nothing for an SMS in another currency than the account's (see
     * [BalanceCalculator.balanceAfter]: it kept the balance, never summing across
     * currencies).
     */
    private fun effectOn(own: AccountBalanceEntity, txn: TransactionEntity, effect: () -> BigDecimal): BigDecimal =
        if (own.smsSource != null && (txn.balanceAfter != null || txn.currency != own.currency)) BigDecimal.ZERO else effect()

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
            ?: return
        if (isManualAccount(latest.bankName, latest.accountLast4)) {
            ensureManualOpening(latest.bankName, latest.accountLast4)
            recomputeManualBalance(latest.bankName, latest.accountLast4)
            return
        }
        val own = ownBalanceRow(latest.bankName, latest.accountLast4, txn.id)
        if (own != null) {
            var effect = effectOn(own, txn) { BalanceCalculator.transferLegEffect(own.isLiability, incoming, amount) }
            if (revert) effect = effect.negate()
            shiftRowAndDerivedAfter(own, effect)
            return
        }
        if (!nowRowIfNoOwnRow) return
        // A message's side found by its last 4 alone (a parsed SMS or statement line that
        // named no bank) never moves an SMS account: the last 4 may be another bank's
        // account, or someone else's. Only a manual account keeps that lookup, above, as
        // its balance is summed by last 4; a row an earlier build wrote is still undone.
        if (atBank == null && txn.smsBody != null) return
        // An amount in another currency than the account's never moves it (never sum
        // across currencies). With no row of its own there, a later undo moves nothing too.
        // Resolved, as an SMS account at a non-INR bank may still store the INR default.
        val accountCurrency = latest.resolvedCurrency
        val bookedCurrency = CurrencyFormatter.resolveAccountCurrency(latest.sourceType, latest.currency, latest.bankName, currencyChosen = false)
        if (txn.currency != accountCurrency && txn.currency != bookedCurrency) return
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
        // Credit cards and loans are excluded — their balance is outstanding owed (spending
        // increases it), which the income-positive recompute would get backwards.
        accountBalanceDao.getOpeningRow(bankName, accountLast4)?.let { return !it.isLiability }
        val latest = accountBalanceDao.getLatestBalance(bankName, accountLast4) ?: return false
        if (latest.sourceType != SOURCE_MANUAL || latest.isLiability) return false
        // Legacy bridge for accounts created before the OPENING model: only treat them
        // as manual if they have no SMS-sourced history. Without this, an SMS-tracked
        // account that merely had a one-off "Update balance" override (latest row MANUAL)
        // would be permanently reclassified as manual on its first write. (Greptile #487)
        return accountBalanceDao.countSmsSourcedBalances(bankName, accountLast4) == 0
    }

    /**
     * Σ of an account's transactions, signed the way balances move. Direct transactions
     * (assigned via `account_number`): INCOME +, everything else −. TRANSFERs are handled
     * separately by their `from_account`/`to_account` (money in when this account is the
     * destination, out when it's the source) and excluded from the direct sum so they're
     * never double-counted — a transfer *into* a manual account would otherwise be dropped.
     */
    private suspend fun signedTransactionSum(
        bankName: String,
        accountLast4: String,
        after: LocalDateTime? = null
    ): BigDecimal {
        return com.pennywiseai.tracker.utils.signedAccountSum(
            bankName = bankName,
            accountLast4 = accountLast4,
            direct = transactionDao.getTransactionsForAccountStrict(bankName, accountLast4),
            transfers = transactionDao.getTransfersForAccount(accountLast4),
            counts = { tx -> after == null || tx.dateTime > after }
        )
    }

    /**
     * The account's balance at [end], as well as the ledger knows it (#13). A
     * manual account's balance is derived, so it's today's figure minus every
     * transaction after [end]; any other account's is its last recorded balance
     * at or before [end] (null when it has none that early).
     */
    suspend fun balanceAsOf(bankName: String, accountLast4: String, end: LocalDateTime): BigDecimal? {
        val latest = accountBalanceDao.getLatestBalance(bankName, accountLast4) ?: return null
        if (isManualAccount(bankName, accountLast4)) {
            return latest.balance - signedTransactionSum(bankName, accountLast4, after = end)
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
    suspend fun getAllLatestBalancesOnce(bypassDemo: Boolean = false): List<AccountBalanceEntity> {
        if (!bypassDemo && demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.accounts.value
        }
        return accountBalanceDao.getAllLatestBalancesOnce()
    }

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
     * Before a delete/restore/edit is written: pin the OPENING anchor of every manual account
     * (own account and both transfer legs) of each version, from the PRE-update
     * snapshot. Pinned after the update, an opening would absorb the edit and the
     * balance would never move (#913, #1530). No-op for SMS accounts.
     */
    suspend fun pinManualOpenings(vararg transactions: TransactionEntity?) {
        for (t in transactions.filterNotNull()) {
            for ((bank, acct) in listOf(
                t.bankName to t.accountNumber,
                t.fromBankName to t.fromAccount,
                t.toBankName to t.toAccount
            )) {
                if (acct == null) continue
                // A leg with no recorded bank resolves by last-4, as shiftTransferLeg does.
                val resolved = bank ?: accountBalanceDao.getLatestBalanceByLast4(acct)?.bankName
                if (resolved != null) ensureManualOpening(resolved, acct)
            }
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
            val sum = signedTransactionSum(bankName, accountLast4)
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
            val current = opening.balance + signedTransactionSum(bankName, accountLast4)
            writeManualCurrentRow(bankName, accountLast4, opening, current)
        }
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
            val sum = signedTransactionSum(bankName, accountLast4)
            accountBalanceDao.updateBalanceById(opening.id, target - sum)
            // current = (target − sum) + sum = target — write it directly instead of
            // re-summing via recomputeManualBalance.
            writeManualCurrentRow(bankName, accountLast4, opening, target)
        }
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
            accountBalanceDao.updateAccountCurrency(bankName, accountLast4, currency)
            setManualCurrentBalance(bankName, accountLast4, targetBalance)
        }
    }

    suspend fun manualAccountRejectsSmsBalance(bankName: String, accountLast4: String, smsCurrency: String): Boolean {
        val opening = accountBalanceDao.getOpeningRow(bankName, accountLast4) ?: return false
        return opening.isLiability || !opening.currency.equals(smsCurrency, ignoreCase = true)
    }

    /**
     * Re-anchors a manual wallet to an SMS-stated balance when the SMS is newer than
     * the manual balance and matches its currency.
     */
    suspend fun anchorManualBalanceToSms(
        bankName: String,
        accountLast4: String,
        balance: BigDecimal,
        currency: String,
        at: LocalDateTime
    ) {
        database.withTransaction {
            val opening = accountBalanceDao.getOpeningRow(bankName, accountLast4) ?: return@withTransaction
            if (opening.isLiability || !opening.currency.equals(currency, ignoreCase = true)) return@withTransaction
            val manual = accountBalanceDao.getManualCurrentRow(bankName, accountLast4)
            if (manual != null && !at.isAfter(manual.timestamp)) return@withTransaction
            val sum = signedTransactionSum(bankName, accountLast4)
            accountBalanceDao.updateBalanceById(opening.id, balance - sum)
            writeManualCurrentRow(bankName, accountLast4, opening, balance, at.plusNanos(1))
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
    }

    /**
     * Seeds a newly added manual account: an OPENING anchor plus its current MANUAL row
     * showing [currentBalance]. Entries may already exist for it (the account was deleted
     * and added again, or a CSV import came first), and the balance the user types is the
     * one after them, so opening = currentBalance − Σtxns, as [setManualCurrentBalance]
     * does. Storing the typed figure as the opening counted those entries twice at the
     * next change (#1805). [template] carries currency / accountType / alias / etc.
     */
    suspend fun seedManualAccount(template: AccountBalanceEntity, currentBalance: BigDecimal) {
        val now = LocalDateTime.now()
        database.withTransaction {
            val existing = signedTransactionSum(template.bankName, template.accountLast4)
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
        }
    }
}
