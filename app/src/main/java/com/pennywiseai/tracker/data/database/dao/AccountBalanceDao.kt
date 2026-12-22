package com.pennywiseai.tracker.data.database.dao

import androidx.room3.*
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import kotlinx.coroutines.flow.Flow
import java.math.BigDecimal
import java.time.LocalDateTime

/** Reads that can outgrow one CursorWindow are @Transaction: see [TransactionDao] (#1500). */
@Dao
interface AccountBalanceDao {
    
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBalance(balance: AccountBalanceEntity): Long
    
    @Query("""
        SELECT * FROM account_balances 
        WHERE bank_name = :bankName AND account_last4 = :accountLast4
        ORDER BY timestamp DESC
        LIMIT 1
    """)
    suspend fun getLatestBalance(bankName: String, accountLast4: String): AccountBalanceEntity?
    
    /**
     * The account's newest row at or before [at]: the balance an SMS stamped
     * [at] moves from. Not [getLatestBalance], which may postdate it (#982).
     */
    @Query("""
        SELECT * FROM account_balances
        WHERE bank_name = :bankName AND account_last4 = :accountLast4 AND timestamp <= :at
        ORDER BY timestamp DESC
        LIMIT 1
    """)
    suspend fun getBalanceAtOrBefore(bankName: String, accountLast4: String, at: LocalDateTime): AccountBalanceEntity?

    /**
     * The account's rows after [after], oldest first. `derived` marks a row the
     * app worked out from the row before it: a "TRANSACTION" row that is a
     * delta (no `sms_source`) or whose SMS stated no balance. Every other row
     * (a stated balance, MANUAL, OPENING, a balance notice) is an anchor (#982).
     * While a resync puts the SMS history back, a derived row created before it
     * began ([frozenBefore]) is an anchor too: it survived the wipe (a delta row,
     * or the row of a deleted, loan-linked or grouped transaction, #1710) already
     * holding the effect of the SMS being put back. One added mid-rebuild isn't.
     */
    @Query("""
        SELECT ab.id AS id, ab.balance AS balance, ab.credit_limit AS creditLimit,
            CASE WHEN ab.source_type = 'TRANSACTION'
                AND (:frozenBefore IS NULL OR ab.created_at >= :frozenBefore)
                AND (ab.sms_source IS NULL OR (t.id IS NOT NULL AND t.balance_after IS NULL))
            THEN 1 ELSE 0 END AS derived
        FROM account_balances ab
        LEFT JOIN transactions t ON t.id = ab.transaction_id
        WHERE ab.bank_name = :bankName AND ab.account_last4 = :accountLast4 AND ab.timestamp > :after
        ORDER BY ab.timestamp ASC
    """)
    suspend fun getBalanceRowsAfter(
        bankName: String,
        accountLast4: String,
        after: LocalDateTime,
        frozenBefore: LocalDateTime?
    ): List<BalanceRowAfter>

    /**
     * [getBalanceRowsAfter] a page at a time (same rule, same order), so a walk that stops
     * at the first anchor reads only the rows up to it, not every later row of the account.
     * Continue with `after` = the last row's timestamp.
     */
    @Query("""
        SELECT ab.id AS id, ab.balance AS balance, ab.credit_limit AS creditLimit,
            CASE WHEN ab.source_type = 'TRANSACTION'
                AND (:frozenBefore IS NULL OR ab.created_at >= :frozenBefore)
                AND (ab.sms_source IS NULL OR (t.id IS NOT NULL AND t.balance_after IS NULL))
            THEN 1 ELSE 0 END AS derived,
            ab.timestamp AS timestamp
        FROM account_balances ab
        LEFT JOIN transactions t ON t.id = ab.transaction_id
        WHERE ab.bank_name = :bankName AND ab.account_last4 = :accountLast4 AND ab.timestamp > :after
        ORDER BY ab.timestamp ASC
        LIMIT :limit
    """)
    suspend fun getBalanceRowsAfterPage(
        bankName: String,
        accountLast4: String,
        after: LocalDateTime,
        frozenBefore: LocalDateTime?,
        limit: Int
    ): List<BalanceRowAt>

    /**
     * The oldest row [transactionId] wrote on one account, read through the
     * (bank, account) index so it never scans other accounts' rows.
     */
    @Query("""
        SELECT * FROM account_balances
        WHERE bank_name = :bankName AND account_last4 = :accountLast4 AND transaction_id = :transactionId
        ORDER BY timestamp ASC
        LIMIT 1
    """)
    suspend fun getOwnBalanceRow(bankName: String, accountLast4: String, transactionId: Long): AccountBalanceEntity?

    /**
     * [getOwnBalanceRow] for a spend on a debit card: the SMS names the card, but its
     * balance row is on the account the card is linked to (#1784).
     */
    @Query("""
        SELECT ab.* FROM account_balances ab
        JOIN cards c ON c.bank_name = ab.bank_name AND c.account_last4 = ab.account_last4
        WHERE c.bank_name = :bankName AND c.card_last4 = :cardLast4 AND c.card_type = 'DEBIT'
            AND ab.transaction_id = :transactionId
        ORDER BY ab.timestamp ASC
        LIMIT 1
    """)
    suspend fun getOwnBalanceRowViaDebitCard(bankName: String, cardLast4: String, transactionId: Long): AccountBalanceEntity?

    @Query("""
        SELECT * FROM account_balances
        WHERE bank_name = :bankName AND account_last4 = :accountLast4
        ORDER BY timestamp DESC
        LIMIT 1
    """)
    fun getLatestBalanceFlow(bankName: String, accountLast4: String): Flow<AccountBalanceEntity?>

    /**
     * Resolves an account when only the last-4 digits are known (e.g. the
     * `from_account` / `to_account` columns on TRANSFER transactions only store
     * `accountLast4`, not the bank). Picks the most-recent balance row across
     * banks; ambiguous in the rare case the user has two accounts with the same
     * last4, which matches the existing dropdown's resolution.
     */
    @Query("""
        SELECT * FROM account_balances
        WHERE account_last4 = :accountLast4
        ORDER BY timestamp DESC
        LIMIT 1
    """)
    suspend fun getLatestBalanceByLast4(accountLast4: String): AccountBalanceEntity?
    
    @Query("""
        SELECT DISTINCT ab1.*
        FROM account_balances ab1
        INNER JOIN (
            SELECT bank_name, account_last4, MAX(timestamp) as max_timestamp
            FROM account_balances
            GROUP BY bank_name, account_last4
        ) ab2
        ON ab1.bank_name = ab2.bank_name
        AND ab1.account_last4 = ab2.account_last4
        AND ab1.timestamp = ab2.max_timestamp
        ORDER BY ab1.balance DESC
    """)
    fun getAllLatestBalances(): Flow<List<AccountBalanceEntity>>

    /**
     * One-shot form of [getAllLatestBalances], for callers that need the account
     * list *inside* a database transaction — collecting a Flow there would
     * observe the very writes the transaction is making.
     */
    @Query("""
        SELECT ab1.* FROM account_balances ab1
        INNER JOIN (
            SELECT bank_name, account_last4, MAX(timestamp) as max_timestamp
            FROM account_balances
            GROUP BY bank_name, account_last4
        ) ab2
        ON ab1.bank_name = ab2.bank_name
        AND ab1.account_last4 = ab2.account_last4
        AND ab1.timestamp = ab2.max_timestamp
        ORDER BY ab1.balance DESC
    """)
    suspend fun getAllLatestBalancesOnce(): List<AccountBalanceEntity>

    /**
     * Removes balance rows the app derived from a transaction — the signed delta
     * snapshots written by `insertBalanceDelta`, which carry a `transaction_id`
     * and no `sms_source`.
     *
     * Deliberately spares anything with an `sms_source`: a bank-reported balance
     * is the bank's own word even though it arrived alongside a transaction, so a
     * wipe of local history must not rewrite it.
     *
     * @return the number of rows removed.
     */
    @Query("DELETE FROM account_balances WHERE transaction_id IS NOT NULL AND sms_source IS NULL")
    suspend fun deleteTransactionDerivedBalances(): Int

    @Transaction
    @Query("SELECT * FROM account_balances ORDER BY timestamp DESC")
    fun getAllBalances(): Flow<List<AccountBalanceEntity>>
    
    @Query("DELETE FROM account_balances")
    suspend fun deleteAllBalances()

    /**
     * Resync companion to [TransactionDao.deleteRebuildableSmsTransactions].
     * Wipes balance entries the SMS re-parse will regenerate, while
     * preserving:
     *
     *  - Entries linked to a transaction that survived the resync
     *    (loan-linked / grouped) — their `transaction_id` still points
     *    at an existing row. Without this, balance time-series develops
     *    gaps because the re-parse short-circuits on hash collision and
     *    never calls processBalanceUpdate() for surviving rows.
     *  - User-curated entries with `source_type` MANUAL or CARD_LINK
     *    (added from the Manage Accounts screen). These have no SMS to
     *    re-derive from, so a wipe would lose them permanently.
     *
     * What it does delete:
     *  - Orphans: `transaction_id` pointed at a transaction wiped this
     *    resync.
     *  - Balance-only SMS notifications (`transaction_id IS NULL` AND
     *    `source_type IS NULL`) — these will be re-inserted by the
     *    re-parse and REPLACE on the (bank, account, timestamp) unique
     *    index, so the wipe-then-rebuild round-trip is a no-op.
     */
    @Query("""
        DELETE FROM account_balances
        WHERE
            (transaction_id IS NOT NULL
             AND transaction_id NOT IN (SELECT id FROM transactions))
            OR
            (transaction_id IS NULL AND source_type IS NULL
             AND NOT EXISTS (
                 SELECT 1 FROM freeze_periods fp
                 WHERE fp.is_enabled = 1
                   AND datetime(timestamp) BETWEEN datetime(fp.start_date_time) AND datetime(fp.end_date_time)
             ))
    """)
    suspend fun deleteRebuildableBalances()
    
    @Query("""
        SELECT DISTINCT ab1.*
        FROM account_balances ab1
        INNER JOIN (
            SELECT bank_name, account_last4, MAX(timestamp) as max_timestamp
            FROM account_balances
            WHERE strftime('%Y-%m', timestamp/1000, 'unixepoch') = strftime('%Y-%m', 'now')
            GROUP BY bank_name, account_last4
        ) ab2
        ON ab1.bank_name = ab2.bank_name
        AND ab1.account_last4 = ab2.account_last4
        AND ab1.timestamp = ab2.max_timestamp
        ORDER BY ab1.balance DESC
    """)
    fun getCurrentMonthLatestBalances(): Flow<List<AccountBalanceEntity>>
    
    @Query("""
        SELECT SUM(balance) as total FROM (
            SELECT DISTINCT 
                ab1.balance
            FROM account_balances ab1
            INNER JOIN (
                SELECT bank_name, account_last4, MAX(timestamp) as max_timestamp
                FROM account_balances
                GROUP BY bank_name, account_last4
            ) ab2 
            ON ab1.bank_name = ab2.bank_name 
            AND ab1.account_last4 = ab2.account_last4 
            AND ab1.timestamp = ab2.max_timestamp
        )
    """)
    fun getTotalBalance(): Flow<BigDecimal?>

    @Transaction
    @Query("""
        SELECT * FROM account_balances
        WHERE bank_name = :bankName AND account_last4 = :accountLast4
        AND timestamp >= :startDate AND timestamp <= :endDate
        ORDER BY timestamp DESC
    """)
    fun getBalanceHistory(
        bankName: String,
        accountLast4: String,
        startDate: LocalDateTime,
        endDate: LocalDateTime
    ): Flow<List<AccountBalanceEntity>>
    
    @Query("""
        SELECT COUNT(DISTINCT bank_name || account_last4) FROM account_balances
    """)
    fun getAccountCount(): Flow<Int>
    
    // Never prune OPENING anchors — they carry an intentionally early timestamp (so
    // they never win "latest"), which would otherwise make them the prime target of a
    // timestamp-cutoff delete and silently break the derived manual-balance model.
    @Query("DELETE FROM account_balances WHERE timestamp < :beforeDate AND (source_type IS NULL OR source_type != 'OPENING')")
    suspend fun deleteOldBalances(beforeDate: LocalDateTime): Int
    
    @Update
    suspend fun updateBalance(balance: AccountBalanceEntity)
    
    @Delete
    suspend fun deleteBalance(balance: AccountBalanceEntity)

    @Transaction
    @Query("""SELECT * FROM account_balances 
        WHERE bank_name = :bankName AND account_last4 = :accountLast4
        ORDER BY timestamp DESC""")
    suspend fun getBalanceHistoryForAccount(bankName: String, accountLast4: String): List<AccountBalanceEntity>
    
    @Query("DELETE FROM account_balances WHERE id = :id")
    suspend fun deleteBalanceById(id: Long)

    @Query("SELECT * FROM account_balances WHERE transaction_id = :transactionId")
    suspend fun getBalancesForTransaction(transactionId: Long): List<AccountBalanceEntity>

    @Query("DELETE FROM account_balances WHERE transaction_id = :transactionId")
    suspend fun deleteBalancesForTransaction(transactionId: Long): Int
    
    @Query("UPDATE account_balances SET balance = :newBalance WHERE id = :id")
    suspend fun updateBalanceById(id: Long, newBalance: BigDecimal)

    @Query("UPDATE account_balances SET balance = :newBalance, credit_limit = :creditLimit WHERE id = :id")
    suspend fun updateBalanceAndLimitById(id: Long, newBalance: BigDecimal, creditLimit: BigDecimal?)
    @Query("""SELECT COUNT(*) FROM account_balances
        WHERE bank_name = :bankName AND account_last4 = :accountLast4""")
    suspend fun getBalanceCountForAccount(bankName: String, accountLast4: String): Int

    @Transaction
    @Query("""
        SELECT * FROM account_balances
        WHERE timestamp >= :startDate
        ORDER BY timestamp ASC
    """)
    fun getBalancesFromDate(startDate: LocalDateTime): Flow<List<AccountBalanceEntity>>

    @Query("DELETE FROM account_balances WHERE bank_name = :bankName AND account_last4 = :accountLast4")
    suspend fun deleteAccount(bankName: String, accountLast4: String): Int

    @Query("UPDATE account_balances SET bank_name = :newBankName WHERE bank_name = :oldBankName AND account_last4 = :accountLast4")
    suspend fun updateAccountBankName(oldBankName: String, accountLast4: String, newBankName: String): Int

    @Query("UPDATE account_balances SET statement_day = :statementDay WHERE bank_name = :bankName AND account_last4 = :accountLast4")
    suspend fun updateStatementDay(bankName: String, accountLast4: String, statementDay: Int?): Int

    @Query("""
        UPDATE account_balances
        SET card_due_day = :dueDay, card_bill_amount = :amount, card_bill_as_of = :asOf
        WHERE bank_name = :bankName AND account_last4 = :accountLast4
    """)
    suspend fun setCardBill(
        bankName: String,
        accountLast4: String,
        dueDay: Int?,
        amount: BigDecimal?,
        asOf: LocalDateTime?,
    ): Int

    @Query("""
        UPDATE account_balances SET
            statement_day = COALESCE(statement_day, :statementDay),
            card_due_day = COALESCE(card_due_day, :dueDay),
            card_bill_amount = COALESCE(card_bill_amount, CASE WHEN currency = :billCurrency THEN :billAmount END),
            card_bill_as_of = COALESCE(card_bill_as_of, CASE WHEN currency = :billCurrency THEN :billAsOf END)
        WHERE bank_name = :bankName AND account_last4 = :accountLast4
    """)
    suspend fun fillMissingAccountFields(
        bankName: String,
        accountLast4: String,
        statementDay: Int?,
        dueDay: Int?,
        billAmount: BigDecimal?,
        billAsOf: LocalDateTime?,
        billCurrency: String,
    ): Int

    @Query("UPDATE account_balances SET profile_id = :profileId WHERE bank_name = :bankName AND account_last4 = :accountLast4")
    suspend fun setAccountProfile(bankName: String, accountLast4: String, profileId: Long): Int

    /** The user picked [currency] for the account: rows in it are trusted to hold it (#1865). */
    @Query("UPDATE account_balances SET currency_chosen = 1 WHERE bank_name = :bankName AND account_last4 = :accountLast4 AND currency = :currency")
    suspend fun setCurrencyChosen(bankName: String, accountLast4: String, currency: String): Int

    @Query("UPDATE account_balances SET alias = :alias WHERE bank_name = :bankName AND account_last4 = :accountLast4")
    suspend fun setAccountAlias(bankName: String, accountLast4: String, alias: String?): Int

    @Query("UPDATE account_balances SET account_type = :accountType, is_credit_card = :isCreditCard WHERE bank_name = :bankName AND account_last4 = :accountLast4")
    suspend fun updateAccountType(bankName: String, accountLast4: String, accountType: String, isCreditCard: Boolean): Int

    @Query("UPDATE account_balances SET account_type = :accountType, is_credit_card = :isCreditCard WHERE bank_name = :bankName AND account_last4 = :accountLast4 AND account_type IS NULL")
    suspend fun fillMissingAccountType(bankName: String, accountLast4: String, accountType: String, isCreditCard: Boolean): Int

    /**
     * Sets the per-account low-balance alert threshold across ALL rows of an
     * account (it is an account-level field). null clears the alert. (#509)
     */
    @Query("UPDATE account_balances SET lowBalanceThreshold = :threshold WHERE bank_name = :bankName AND account_last4 = :accountLast4")
    suspend fun setLowBalanceThreshold(bankName: String, accountLast4: String, threshold: BigDecimal?): Int

    // ─────────────────────────────────────────────────────────────────────────
    // Manual/cash account balance recompute support.
    //
    // A manual account's displayed balance = opening + Σ(its transactions). The
    // opening is stored in a single OPENING row at an early timestamp (so it never
    // wins "latest by timestamp"); the displayed value lives in a single MANUAL row
    // that recompute refreshes. See AccountBalanceRepository.recomputeManualBalance.
    // ─────────────────────────────────────────────────────────────────────────

    @Query("""
        SELECT * FROM account_balances
        WHERE bank_name = :bankName AND account_last4 = :accountLast4
        AND source_type = 'OPENING'
        ORDER BY timestamp ASC
        LIMIT 1
    """)
    suspend fun getOpeningRow(bankName: String, accountLast4: String): AccountBalanceEntity?

    @Query("""
        SELECT * FROM account_balances
        WHERE bank_name = :bankName AND account_last4 = :accountLast4
        AND source_type = 'MANUAL'
        ORDER BY timestamp DESC
        LIMIT 1
    """)
    suspend fun getManualCurrentRow(bankName: String, accountLast4: String): AccountBalanceEntity?

    @Query("""
        SELECT MIN(timestamp) FROM account_balances
        WHERE bank_name = :bankName AND account_last4 = :accountLast4
    """)
    suspend fun getEarliestBalanceTimestamp(bankName: String, accountLast4: String): LocalDateTime?

    @Query("UPDATE account_balances SET balance = :balance, timestamp = :timestamp WHERE id = :id")
    suspend fun updateBalanceAndTimestampById(id: Long, balance: BigDecimal, timestamp: LocalDateTime)

    @Query("UPDATE account_balances SET currency = :currency WHERE bank_name = :bankName AND account_last4 = :accountLast4")
    suspend fun updateAccountCurrency(bankName: String, accountLast4: String, currency: String): Int

    /**
     * Count of SMS-sourced balance rows for an account. Real bank SMS balances always
     * carry a non-null `sms_source`, so a positive count means the account is
     * SMS-tracked — used to keep the manual-balance recompute away from SMS accounts
     * that merely had a one-off "Update balance" override.
     */
    @Query("""
        SELECT COUNT(*) FROM account_balances
        WHERE bank_name = :bankName AND account_last4 = :accountLast4
        AND sms_source IS NOT NULL
    """)
    suspend fun countSmsSourcedBalances(bankName: String, accountLast4: String): Int

    /**
     * Count of balance rows for an account that represent an *independent* balance
     * signal — anything not derived from a transaction (a balance-only SMS, a MANUAL
     * override, an OPENING row, a card link). A phantom account left behind by GPay
     * dedup has only orphaned `TRANSACTION`-source rows, so a zero here (combined with
     * zero surviving transactions) marks it safe to delete without touching a real
     * balance-tracked account (#456).
     */
    @Query("""
        SELECT COUNT(*) FROM account_balances
        WHERE bank_name = :bankName AND account_last4 = :accountLast4
        AND (source_type IS NULL OR source_type != 'TRANSACTION')
    """)
    suspend fun countIndependentBalances(bankName: String, accountLast4: String): Int

    /** Distinct account numbers that have balance rows for a given bank. */
    @Query("SELECT DISTINCT account_last4 FROM account_balances WHERE bank_name = :bankName")
    suspend fun getAccountLast4sForBank(bankName: String): List<String>

    /**
     * Count of balance rows still linked to a transaction (`transaction_id` non-null).
     * A GPay phantom's residue rows were never linked (they were inserted with a null
     * transaction_id on a hash-conflict IGNORE), so a positive count means this account
     * carries balance history tied to real — possibly only soft-deleted — transactions
     * and must NOT be treated as a phantom (#456).
     */
    @Query("""
        SELECT COUNT(*) FROM account_balances
        WHERE bank_name = :bankName AND account_last4 = :accountLast4
        AND transaction_id IS NOT NULL
    """)
    suspend fun countTransactionLinkedBalances(bankName: String, accountLast4: String): Int

    /** See [BALANCE_SOURCE_ROWS_SQL]. */
    @Query(BALANCE_SOURCE_ROWS_SQL)
    fun getBalanceSourceRows(): Flow<List<BalanceSourceRow>>
}

/**
 * One row per distinct (account, source_type, did-the-bank-state-this-row's-balance):
 * the input to [com.pennywiseai.tracker.utils.BalanceCalculator.unanchoredAccounts].
 * `statedBalance` is null when the row has no (surviving) transaction. A row counts as
 * stated only when it holds its SMS's own figure (`sms_source` set) and that SMS stated
 * a balance, the rule [AccountBalanceDao.getBalanceRowsAfter] uses for an anchor. A row
 * the app wrote for a transaction (an edit's correction, a transfer leg) has
 * no `sms_source`, so the stated balance of the account the SMS came from doesn't anchor
 * it. (#982)
 */
internal const val BALANCE_SOURCE_ROWS_SQL = """
    SELECT DISTINCT ab.bank_name AS bankName, ab.account_last4 AS accountLast4,
        ab.source_type AS sourceType,
        CASE WHEN t.id IS NULL THEN NULL
            WHEN ab.sms_source IS NOT NULL AND t.balance_after IS NOT NULL THEN 1
            ELSE 0 END AS statedBalance
    FROM account_balances ab
    LEFT JOIN transactions t ON t.id = ab.transaction_id
"""

/** See [AccountBalanceDao.getBalanceRowsAfter]. */
data class BalanceRowAfter(val id: Long, val balance: BigDecimal, val creditLimit: BigDecimal?, val derived: Boolean)

/** See [AccountBalanceDao.getBalanceRowsAfterPage]. */
data class BalanceRowAt(
    val id: Long,
    val balance: BigDecimal,
    val creditLimit: BigDecimal?,
    val derived: Boolean,
    val timestamp: LocalDateTime
)

/** See [AccountBalanceDao.getBalanceSourceRows]. */
data class BalanceSourceRow(
    val bankName: String,
    val accountLast4: String,
    val sourceType: String?,
    val statedBalance: Boolean?
)
