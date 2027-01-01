package com.pennywiseai.tracker.data.database.dao

import androidx.room3.*
import com.pennywiseai.core.dates.LocalDateTime
import com.pennywiseai.core.decimal.Decimal
import com.pennywiseai.core.decimal.Decimals
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.rules.MerchantSuggestion
import com.pennywiseai.tracker.data.database.rules.MerchantSuggestions
import kotlinx.coroutines.flow.Flow

/** A transfer's source bank. A source with no bank that is the row's own account is at the
 * row's bank, as shiftTransferLeg reads it. */
private const val FROM_BANK_SQL = """IFNULL(transactions.from_bank_name,
            CASE WHEN transactions.account_number = transactions.from_account THEN transactions.bank_name END)"""

/** The newest stored type of a transfer's source account, '' when it has none. */
private const val FROM_TYPE_SQL = """IFNULL((
        SELECT UPPER(ab.account_type) FROM account_balances ab
        WHERE ab.bank_name = $FROM_BANK_SQL
          AND ab.account_last4 = transactions.from_account
          AND ab.account_type IS NOT NULL
        ORDER BY ab.timestamp DESC, ab.id DESC LIMIT 1), '')"""

/** The newest stored type of a transfer's destination account, '' when it has none. */
private const val TO_TYPE_SQL = """IFNULL((
        SELECT UPPER(ab.account_type) FROM account_balances ab
        WHERE ab.bank_name = transactions.to_bank_name AND ab.account_last4 = transactions.to_account
          AND ab.account_type IS NOT NULL
        ORDER BY ab.timestamp DESC, ab.id DESC LIMIT 1), '')"""

/** The currency a transfer's destination account is kept in; null when it has none. */
private const val TO_CURRENCY_SQL = """(
        SELECT ab.currency FROM account_balances ab
        WHERE ab.bank_name = transactions.to_bank_name AND ab.account_last4 = transactions.to_account
        ORDER BY ab.timestamp DESC, ab.id DESC LIMIT 1)"""

private const val TO_ACCOUNT_DELETED_SQL = """(to_bank_name IS NOT NULL AND to_account IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM account_balances ab
        WHERE ab.bank_name = transactions.to_bank_name AND ab.account_last4 = transactions.to_account))"""

private const val FROM_ACCOUNT_DELETED_SQL = """(from_account IS NOT NULL AND $FROM_BANK_SQL IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM account_balances ab
        WHERE ab.bank_name = $FROM_BANK_SQL AND ab.account_last4 = transactions.from_account))"""

/** Into a Loan account, not from another one. */
private const val SPENDING_NOW_SQL = "($FROM_TYPE_SQL != 'LOAN' AND $TO_TYPE_SQL = 'LOAN')"

/** Into an Investment account, not from another one, in the currency the account is kept in:
 * its balance and what was put in count only that currency's transfers. */
private const val INVESTMENT_NOW_SQL =
    "($FROM_TYPE_SQL != 'INVESTMENT' AND $TO_TYPE_SQL = 'INVESTMENT' AND transactions.currency = $TO_CURRENCY_SQL)"

/** A transfer into or out of an Investment account, a fund-to-fund switch included. */
internal const val MOVES_INVESTMENT_SQL = "(transaction_type = 'TRANSFER' AND 'INVESTMENT' IN ($FROM_TYPE_SQL, $TO_TYPE_SQL))"

// `counts_as_spending` and `counts_as_investment` as they should be stored: a TRANSFER whose
// destination is a Loan account (#1830), or an Investment one (#1799). A credit card is neither,
// so a card bill payment stays out of spending. Nor is a transfer between two loans (refinancing
// spends nothing) or between two investments (a switch invests nothing new).
// An account's type is its newest typed row's: a backup merge can leave older rows of another type.
// A row whose destination account no longer exists keeps its flag: deleting a
// paid-off loan or a sold fund must not change past months' totals.
internal const val COUNTS_AS_SPENDING_SQL = """
    UPDATE transactions SET
      counts_as_spending = (transaction_type = 'TRANSFER' AND CASE WHEN $TO_ACCOUNT_DELETED_SQL
        THEN counts_as_spending ELSE $SPENDING_NOW_SQL END),
      counts_as_investment = (transaction_type = 'TRANSFER' AND CASE WHEN $TO_ACCOUNT_DELETED_SQL
        THEN counts_as_investment ELSE $INVESTMENT_NOW_SQL END)
"""

// [COUNTS_AS_SPENDING_SQL] for rows nobody just wrote: a row whose named source account no
// longer exists also keeps its flag while its destination is still of the type, as that source's
// type is gone. A switch out of a deleted fund must not turn into money newly invested. A row
// just written (a debit-card SIP: the card has no balance row) is still flagged from scratch.
internal const val REFRESH_ALL_COUNTS_SQL = """
    UPDATE transactions SET
      counts_as_spending = (transaction_type = 'TRANSFER' AND CASE
        WHEN $TO_ACCOUNT_DELETED_SQL OR ($FROM_ACCOUNT_DELETED_SQL AND $TO_TYPE_SQL = 'LOAN')
        THEN counts_as_spending ELSE $SPENDING_NOW_SQL END),
      counts_as_investment = (transaction_type = 'TRANSFER' AND CASE
        WHEN $TO_ACCOUNT_DELETED_SQL OR ($FROM_ACCOUNT_DELETED_SQL AND $TO_TYPE_SQL = 'INVESTMENT')
        THEN counts_as_investment ELSE $INVESTMENT_NOW_SQL END)
    WHERE transaction_type = 'TRANSFER' OR counts_as_spending = 1 OR counts_as_investment = 1
"""

/** Whether counts_as_spending or counts_as_investment may need setting or clearing after writing this row. */
private fun TransactionEntity.mayCountAsSpending() =
    transactionType == TransactionType.TRANSFER || countsAsSpending || countsAsInvestment

/**
 * Whether row `t` belongs to the `:profileId` profile (null for all); see [MERCHANT_SUGGESTIONS_SQL].
 * A linked debit card's row has its account's profile, even where the card left an account of its
 * own behind (Personal, as nobody chose its profile).
 *
 * ponytail: a listed Personal account with the card's digits (a separate one, or the card's own
 * leftover that isn't recognised as one) follows the card here, unlike in `buildProfileAccountKeys`.
 * Only the recent list and merchant suggestions read this.
 */
internal const val IN_PROFILE_SQL = """
    (:profileId IS NULL OR COALESCE(
        t.profile_id,
        NULLIF((SELECT b.profile_id FROM account_balances b
            WHERE b.bank_name = t.bank_name AND b.account_last4 = t.account_number LIMIT 1), 1),
        (SELECT b.profile_id FROM cards c
            INNER JOIN account_balances b ON b.bank_name = c.bank_name AND b.account_last4 = c.account_last4
            WHERE c.card_type = 'DEBIT' AND c.bank_name = t.bank_name AND c.card_last4 = t.account_number LIMIT 1),
        1
    ) = :profileId)
"""

/**
 * Rows of account `:accountLast4` (of `:bankName`), or of a debit card linked to it. Not a card
 * whose digits are also a listed account's: those rows are that one's, as in `buildProfileAccountKeys`.
 */
private const val IN_ACCOUNT_OR_ITS_CARDS = """
    (account_number = :accountLast4 OR account_number IN (
        SELECT c.card_last4 FROM cards c
        WHERE c.card_type = 'DEBIT' AND c.bank_name = :bankName AND c.account_last4 = :accountLast4
            AND NOT EXISTS (SELECT 1 FROM account_balances ab1
                WHERE ab1.bank_name = c.bank_name AND ab1.account_last4 = c.card_last4 AND $NOT_A_LINKED_CARDS_LEFTOVER)
    ))
"""

/**
 * Past merchants for a merchant field (#1392): those whose name or alias contains `:term`
 * (escaped with [MerchantSuggestions.likeTerm]), from the `:profileId` profile (null for
 * all), names starting with it first, then by use and by last use. Spellings that differ
 * only in case count as one, under the latest, or under the one the user named if any:
 * an alias belongs to one exact spelling, so filling that one keeps the alias.
 *
 * A row's profile is its own, else its account's, else Personal, like
 * `effectiveProfileId`. Rows the quick add named after their category (no "where"
 * typed) aren't merchants. Plain SQL from SQLite 3.18 (minSdk 26): one `max()` keeps
 * the bare `name` on the latest row.
 */
internal const val MERCHANT_SUGGESTIONS_SQL = """
        WITH merchants AS (
            SELECT t.merchant_name AS name, COUNT(*) AS uses, MAX(t.date_time) AS lastUsed
            FROM transactions t
            WHERE t.is_deleted = 0
                AND t.merchant_name != t.category
                AND (t.merchant_name LIKE '%' || :term || '%' ESCAPE '\'
                    OR t.merchant_name COLLATE NOCASE IN (SELECT merchant_name FROM merchant_aliases
                        WHERE alias LIKE '%' || :term || '%' ESCAPE '\'))
                AND $IN_PROFILE_SQL
            GROUP BY t.merchant_name COLLATE NOCASE
        )
        SELECT COALESCE(a.merchant_name, m.name) AS merchantName, a.alias AS alias, m.uses AS uses, m.lastUsed AS lastUsed
        FROM merchants m
        LEFT JOIN merchant_aliases a ON a.merchant_name = (
            SELECT n.merchant_name FROM merchant_aliases n
            WHERE n.merchant_name = m.name COLLATE NOCASE
            ORDER BY n.updated_at DESC LIMIT 1
        )
        ORDER BY (m.name LIKE :term || '%' ESCAPE '\'
                OR IFNULL(a.alias LIKE :term || '%' ESCAPE '\', 0)) DESC,
            uses DESC, lastUsed DESC
        LIMIT :limit
    """

/**
 * Every past merchant name in the `:profileId` profile (null for all), scoped like
 * [MERCHANT_SUGGESTIONS_SQL]; rows the quick add named after their category aren't merchants.
 */
internal const val PROFILE_MERCHANTS_SQL = """
        SELECT DISTINCT t.merchant_name FROM transactions t
        WHERE t.is_deleted = 0 AND t.merchant_name != t.category AND $IN_PROFILE_SQL
        ORDER BY t.merchant_name ASC
    """

/**
 * An account's rows for its details screen: those filed under it (or under its bank
 * with no account), plus standalone transfers that name it on either side. A transfer
 * is one row filed under one account (the source for a manual one, the account whose
 * SMS created it otherwise), so the other side only finds it by `to_bank_name` /
 * `to_account` or `from_bank_name` / `from_account`, matched exactly. A bank name is
 * only set when the user, a rule or ATM routing chose that account, on the side that is
 * the SMS's own account (#1742), or when a transfer SMS moved your other account at the
 * same bank (SmsTransferLinker), so a side an SMS
 * only names by last 4 never matches. Marked pairs, whose legs are already filed one
 * per account, are left to their own rows. One SELECT, so a row that matches more
 * than one way is listed once. Mirrors `TransferRows.isStandaloneTransferFor`.
 *
 * The NOT EXISTS leaves out a transfer the account already has its own row for (its
 * bank's own SMS, or the other half of two transfers edited one by one): same amount and
 * currency within TransferPairs' MATCH_WINDOW (60 min = 3600 s), money in for a target,
 * money out for a source. Mirrors `TransferRows.hasOwnRowFor`; change both together.
 */
internal const val TRANSACTIONS_BY_ACCOUNT_SQL = """
        SELECT * FROM transactions t
        WHERE t.is_deleted = 0
        AND (
            (t.bank_name = :bankName AND (t.account_number = :accountLast4 OR t.account_number IS NULL))
            OR (
                t.transaction_type = 'TRANSFER'
                AND t.transfer_pair_id IS NULL
                AND (
                    (t.to_bank_name = :bankName AND t.to_account = :accountLast4)
                    OR (t.from_bank_name = :bankName AND t.from_account = :accountLast4)
                )
                AND NOT EXISTS (
                    SELECT 1 FROM transactions o
                    WHERE o.is_deleted = 0
                    AND o.bank_name = :bankName AND o.account_number = :accountLast4
                    AND o.currency = t.currency
                    AND CAST(o.amount AS REAL) = CAST(t.amount AS REAL)
                    AND ABS(strftime('%s', o.date_time) - strftime('%s', t.date_time)) <= 3600
                    AND (
                        (t.to_bank_name = :bankName AND t.to_account = :accountLast4
                            AND o.transaction_type IN ('INCOME', 'TRANSFER'))
                        OR (t.from_bank_name = :bankName AND t.from_account = :accountLast4
                            AND o.transaction_type IN ('EXPENSE', 'TRANSFER'))
                    )
                )
            )
        )
        ORDER BY t.date_time DESC
    """

/** A row a rebuild may delete: its id and the SMS sender and body it was parsed from. */
data class RebuildCandidate(val id: Long, val smsSender: String?, val smsBody: String?)

/**
 * The "rebuild from scratch" delete (#1497): of [TransactionDao.getRebuildableSmsTransactions],
 * only rows whose (sender, body) pair the inbox still holds go, and only when the inbox holds it at least as many times as there are such rows ([inboxMessages] counts messages per pair); the rest could not be re-read, so they stay.
 */
suspend fun TransactionDao.deleteRebuildableSmsTransactions(
    notificationAliases: List<String>,
    from: LocalDateTime,
    inboxMessages: Map<Pair<String, String>, Int>
): Set<Pair<String, String>> {
    val deleted = getRebuildableSmsTransactions(notificationAliases, from)
        .filter { it.smsBody?.isNotBlank() == true && it.smsSender != null }
        .groupBy { it.smsSender!! to it.smsBody!! }
        // More rows than messages: we can't tell which row lost its message, so keep them all.
        .filter { (key, rows) -> rows.size <= (inboxMessages[key] ?: 0) }
    deleted.values.flatten()
        .map { it.id }
        .chunked(500)
        .forEach { deleteTransactionsByIds(it) }
    // The (sender, body) pairs of the deleted rows, for the scan to keep them out of a trip.
    return deleted.keys
}

/**
 * Every list read here is @Transaction (#1500). The system SQLite reads a result in
 * CursorWindows of about 3,500 transaction rows and re-runs the query for each later
 * window; outside a transaction a write in between shifts the rows, or crashes the read
 * with "Couldn't read row N from CursorWindow" when the result has shrunk. A transaction
 * keeps every window on one snapshot.
 */
@Dao
interface TransactionDao {

    // ── Split-bill shares (#346): transactions.lent_shares_total mirrors loan_shares ──

    @Transaction
    @Query("SELECT amount FROM loan_shares WHERE transaction_id = :transactionId")
    suspend fun getShareAmounts(transactionId: Long): List<Decimal>

    @Query("UPDATE transactions SET lent_shares_total = :total, updated_at = strftime('%Y-%m-%dT%H:%M:%f', 'now', 'localtime') WHERE id = :transactionId")
    suspend fun setLentSharesTotal(transactionId: Long, total: Decimal?)

    @Query("UPDATE loan_shares SET transaction_id = :toId WHERE transaction_id = :fromId")
    suspend fun repointShares(fromId: Long, toId: Long)

    /**
     * Re-derives `lent_shares_total` from the transaction's `loan_shares` rows,
     * the one source of truth; a no-op (no `updated_at` bump) when it already agrees.
     */
    @androidx.room3.Transaction
    suspend fun syncLentSharesTotal(transactionId: Long) {
        val current = getTransactionById(transactionId) ?: return
        val amounts = getShareAmounts(transactionId)
        val total = if (amounts.isEmpty()) null else amounts.fold(Decimals.ZERO, Decimal::add)
        val same = if (total == null || current.lentSharesTotal == null) total == current.lentSharesTotal
        else total.compareTo(current.lentSharesTotal) == 0
        if (!same) setLentSharesTotal(transactionId, total)
    }

    /**
     * Moves a duplicate's split shares to the row that survives it, when that
     * row can take them: an expense in the same currency, not marked as a loan,
     * not split itself, and at least as large. Returns whether they moved.
     */
    @androidx.room3.Transaction
    suspend fun moveSharesToKeeper(fromId: Long, toId: Long): Boolean {
        if (fromId == toId) return false
        val moving = getShareAmounts(fromId)
        if (moving.isEmpty()) return false
        val from = getTransactionById(fromId) ?: return false
        val keeper = getTransactionById(toId) ?: return false
        val fits = keeper.transactionType == TransactionType.EXPENSE && keeper.loanId == null &&
            getShareAmounts(toId).isEmpty() && keeper.currency.equals(from.currency, ignoreCase = true) &&
            moving.fold(Decimals.ZERO, Decimal::add) <= keeper.amount
        if (!fits) return false
        repointShares(fromId, toId)
        syncLentSharesTotal(fromId)
        syncLentSharesTotal(toId)
        return true
    }
    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE (currency = :currency AND updated_at >= :start AND updated_at <= :end)
        OR (currency != :currency AND id IN (
            SELECT transaction_id FROM webhook_delivered_transactions WHERE profile_id = :profileId
        ))
        ORDER BY updated_at, id
    """)
    suspend fun getWebhookChanges(start: LocalDateTime, end: LocalDateTime, currency: String, profileId: String = ""): List<TransactionEntity>

    @Transaction
    @Query("""
        SELECT * FROM transactions WHERE currency != :currency AND id IN (
            SELECT transaction_id FROM webhook_delivered_transactions WHERE profile_id = :profileId
        ) ORDER BY updated_at, id
    """)
    suspend fun getWebhookCurrencyRemovals(currency: String, profileId: String): List<TransactionEntity>

    @Transaction
    @Query("SELECT * FROM transactions WHERE is_deleted = 0 ORDER BY date_time DESC")
    fun getAllTransactions(): Flow<List<TransactionEntity>>

    /** Receipt photo paths of non-deleted transactions, for the backup restore (#839). */
    @Query("SELECT receipt_path FROM transactions WHERE is_deleted = 0 AND receipt_path IS NOT NULL")
    suspend fun getReceiptPaths(): List<String>

    @Query("SELECT * FROM transactions WHERE id = :transactionId")
    suspend fun getTransactionById(transactionId: Long): TransactionEntity?

    /** For a handful of ids (a suggested bill's payments), not a whole ledger. */
    @Query("SELECT * FROM transactions WHERE id IN (:ids)")
    suspend fun getTransactionsByIds(ids: List<Long>): List<TransactionEntity>

    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE is_deleted = 0
        AND date_time BETWEEN :startDate AND :endDate
        ORDER BY date_time DESC
    """)
    fun getTransactionsBetweenDates(
        startDate: LocalDateTime,
        endDate: LocalDateTime
    ): Flow<List<TransactionEntity>>

    /**
     * Optimized query that filters transactions at the database level.
     * Combines date range, currency, and transaction type filters to reduce memory usage.
     *
     * @param startDate Start of the date range (inclusive)
     * @param endDate End of the date range (inclusive)
     * @param currency Currency code to filter by (e.g., "INR", "USD")
     * @param transactionType Optional transaction type filter (null means all types)
     * @return Flow of filtered transactions ordered by date descending
     */
    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE is_deleted = 0
        AND date_time BETWEEN :startDate AND :endDate
        AND currency = :currency
        AND (:transactionType IS NULL OR transaction_type = :transactionType)
        ORDER BY date_time DESC
    """)
    fun getTransactionsFiltered(
        startDate: LocalDateTime,
        endDate: LocalDateTime,
        currency: String,
        transactionType: TransactionType?
    ): Flow<List<TransactionEntity>>

    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE is_deleted = 0
        AND transaction_type = :type
        ORDER BY date_time DESC
    """)
    fun getTransactionsByType(type: TransactionType): Flow<List<TransactionEntity>>

    @Transaction
    @Query("""
        SELECT category FROM transactions
        WHERE is_deleted = 0
        GROUP BY category
        ORDER BY COUNT(*) DESC
    """)
    suspend fun getCategoriesByUsage(): List<String>

    /** Categories by how many transactions used them since [since], most first (#1058). */
    @Transaction
    @Query("""
        SELECT category FROM transactions
        WHERE is_deleted = 0 AND date_time >= :since
        GROUP BY category
        ORDER BY COUNT(*) DESC
    """)
    fun observeCategoriesByUsageSince(since: LocalDateTime): Flow<List<String>>

    /** Past merchants matching [term] (#1392), best first; see [MERCHANT_SUGGESTIONS_SQL]. */
    @Transaction
    @Query(MERCHANT_SUGGESTIONS_SQL)
    suspend fun suggestMerchants(term: String, profileId: Long?, limit: Int): List<MerchantSuggestion>

    /** Past merchant names in one profile (null for all); see [PROFILE_MERCHANTS_SQL]. */
    @Transaction
    @Query(PROFILE_MERCHANTS_SQL)
    suspend fun getMerchantsInProfile(profileId: Long?): List<String>

    /** The trip running at [now] (#1463); at most one, since saving a trip refuses overlaps. */
    @Query("""
        SELECT * FROM transaction_groups
        WHERE trip_start IS NOT NULL AND trip_start <= :now AND (trip_end IS NULL OR trip_end >= :now)
        ORDER BY trip_start DESC LIMIT 1
    """)
    suspend fun getRunningTrip(now: LocalDateTime): com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity?

    /**
     * Repair for a trip deleted between the lookup and the insert (transactions.group_id has no
     * foreign key): a row stored with a group that no longer exists goes back to no group. Plain
     * statements, no transaction scope of their own, so they are safe inside the callers' ones.
     */
    @Query("UPDATE transactions SET group_id = NULL WHERE id = :id AND group_id IS NOT NULL AND group_id NOT IN (SELECT id FROM transaction_groups)")
    suspend fun clearDanglingGroup(id: Long)

    @Query("UPDATE transactions SET group_id = NULL WHERE transaction_hash IN (:hashes) AND group_id IS NOT NULL AND group_id NOT IN (SELECT id FROM transaction_groups)")
    suspend fun clearDanglingGroups(hashes: List<String>)

    /**
     * Saves a row that may have just joined a trip and clears a group deleted since the lookup,
     * as one commit, with its counts_as_spending (#1830). No statement throws (the insert ignores
     * a duplicate), so nesting this inside a caller's transaction cannot fail it.
     */
    @Transaction
    suspend fun insertClearingDanglingGroup(transaction: TransactionEntity): Long {
        val id = insertTransaction(transaction)
        if (id != -1L && transaction.groupId != null) clearDanglingGroup(id)
        if (id != -1L && transaction.mayCountAsSpending()) refreshCountsAsSpending(listOf(id))
        return id
    }

    /** [insertClearingDanglingGroup] for a batch: one read-free repair per 500 grouped rows. Returns each row's id, -1 if ignored. */
    @Transaction
    suspend fun insertAllClearingDanglingGroups(transactions: List<TransactionEntity>): List<Long> {
        val ids = insertTransactions(transactions)
        transactions.filter { it.groupId != null }.map { it.transactionHash }.chunked(500).forEach { clearDanglingGroups(it) }
        ids.filterIndexed { i, id -> id != -1L && transactions[i].mayCountAsSpending() }
            .chunked(500).forEach { refreshCountsAsSpending(it) }
        return ids
    }

    @Query("SELECT transaction_hash FROM trip_exclusions WHERE group_id = :groupId")
    suspend fun getTripExclusions(groupId: Long): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTransaction(transaction: TransactionEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTransactions(transactions: List<TransactionEntity>): List<Long>

    @Update
    suspend fun updateTransaction(transaction: TransactionEntity)

    @Query("UPDATE transactions SET balance_after = NULL WHERE id = :id")
    suspend fun clearBalanceAfter(id: Long)

    @Delete
    suspend fun deleteTransaction(transaction: TransactionEntity)

    @Query("DELETE FROM transactions WHERE id = :transactionId")
    suspend fun deleteTransactionById(transactionId: Long)

    /** @return the number of rows actually removed. */
    @Query("DELETE FROM transactions")
    suspend fun deleteAllTransactions(): Int

    /**
     * Every row in the table, soft-deleted ones included, observed so the
     * "delete all" confirmation keeps showing what it is actually about to
     * remove — a background SMS scan writing a row while the dialog is open
     * moves the number the user is consenting to, rather than leaving them
     * looking at a stale one.
     */
    @Query("SELECT COUNT(*) FROM transactions")
    fun observeAllTransactionCount(): Flow<Int>

    /** Per bank, the payments its messages named no account for; the rule is [com.pennywiseai.tracker.data.ledger.MissingAccounts.isMissing]. */
    @Query("""
        SELECT bank_name AS bankName, COUNT(*) AS count FROM transactions
        WHERE (account_number IS NULL OR TRIM(account_number) = '') AND sms_body IS NOT NULL AND is_deleted = 0
            AND transaction_type != 'TRANSFER' AND bank_name IS NOT NULL
            AND (sms_sender IS NULL OR (sms_sender != :statementSender AND sms_sender NOT LIKE '% PDF'))
        GROUP BY bank_name
    """)
    fun observeMissingAccountCounts(
        statementSender: String = com.pennywiseai.tracker.data.statement.StatementTableParser.STATEMENT_SENDER
    ): Flow<List<MissingAccountCount>>

    /** Live count of transactions the user can see (soft-deleted rows excluded). */
    @Query("SELECT COUNT(*) FROM transactions WHERE is_deleted = 0")
    fun observeActiveTransactionCount(): Flow<Int>

    /** Live count of visible transactions from these senders, or from any address (a sender the user added to email reading). */
    @Query("SELECT COUNT(*) FROM transactions WHERE is_deleted = 0 AND (sms_sender IN (:senders) OR sms_sender LIKE '%@%')")
    fun observeCountFromSendersOrAddresses(senders: Set<String>): Flow<Int>

    /** Every row [observeCountFromSendersOrAddresses] can count, deleted ones included. */
    @Query("SELECT * FROM transactions WHERE sms_sender IN (:senders) OR sms_sender LIKE '%@%'")
    suspend fun getAllFromSendersOrAddresses(senders: Set<String>): List<TransactionEntity>

    /**
     * One-shot row count, read *inside* the delete-all transaction to check that
     * the table still holds exactly what the user confirmed before anything is
     * removed.
     */
    @Query("SELECT COUNT(*) FROM transactions")
    suspend fun countAllTransactions(): Int

    /**
     * The "rebuild from scratch" resync's candidates: the rows the SMS inbox can
     * rebuild — active, parsed from an SMS, and not loan-linked, grouped
     * (#401), split with people (#346), put toward a goal (#914: the hard delete would cascade the
     * contribution away), marked reimbursable or the payment that paid one back (#1389: a
     * re-parsed row has no mark, and the link has no foreign key), or linked as money back
     * (#1525: the hard delete would cascade the link away), or turned into a transfer into a
     * loan or investment account (#1830, #1799: the re-parsed row wouldn't name it, and the
     * account would lose the money put in), or a transfer out of an investment account (a
     * switch between two funds counts as neither, but would lose its funds all the same). Everything else is kept,
     * since nothing would bring it back:
     * manual / chat / CSV / recurring rows (no sender), PDF imports ("… PDF"
     * sender), bank-app notification rows ([notificationAliases]), and rows
     * the user deleted (kept so the rescan doesn't resurrect them, #703).
     * Only rows dated at/after [from] go: the rebuild re-reads the inbox from
     * there, so an older SMS row would never come back.
     *
     * These are only candidates: the caller deletes (via [deleteTransactionsByIds]) just
     * those whose message is still in the inbox (#1497), since a row whose SMS is gone
     * would never come back. Re-parse uses `transaction_hash` UNIQUE +
     * `OnConflictStrategy.IGNORE`, so the surviving rows are not duplicated when SMS is
     * re-read.
     */
    @Transaction
    @Query("""
        SELECT id, sms_sender AS smsSender, sms_body AS smsBody FROM transactions
        WHERE loan_id IS NULL AND group_id IS NULL AND is_deleted = 0
          AND id NOT IN (SELECT transaction_id FROM goal_contributions WHERE transaction_id IS NOT NULL)
          AND id NOT IN (SELECT transaction_id FROM loan_shares)
          AND reimbursement_status IS NULL
          AND id NOT IN (SELECT reimbursed_by_id FROM transactions WHERE reimbursed_by_id IS NOT NULL)
          AND id NOT IN (SELECT purchase_id FROM refund_links)
          AND id NOT IN (SELECT refund_id FROM refund_links)
          AND counts_as_spending = 0 AND counts_as_investment = 0
          AND NOT $MOVES_INVESTMENT_SQL
          AND sms_sender IS NOT NULL
          AND sms_sender NOT LIKE '% PDF'
          AND sms_sender NOT IN (:notificationAliases)
          AND transaction_hash NOT LIKE 'taught_%'
          AND date_time >= :from
    """)
    suspend fun getRebuildableSmsTransactions(
        notificationAliases: List<String>,
        from: LocalDateTime
    ): List<RebuildCandidate>

    /** Removes the rows [ids]; callers keep each call under SQLite's 999 bind limit. */
    @Query("DELETE FROM transactions WHERE id IN (:ids)")
    suspend fun deleteTransactionsByIds(ids: List<Long>)

    /**
     * Moves [merchantName]'s other live rows of [types] to [newCategory] (the
     * "Update existing transactions" box). Spaces around the name and case are
     * ignored; loan-linked, split-bill and category-split rows are left alone,
     * as is a refund when the edited row is a purchase. Same rows as
     * [countRecategorizableForMerchant].
     */
    @Query("UPDATE transactions SET category = :newCategory, updated_at = strftime('%Y-%m-%dT%H:%M:%f', 'now', 'localtime') WHERE " + RECATEGORIZABLE_FOR_MERCHANT)
    suspend fun updateCategoryForMerchant(merchantName: String, types: List<String>, excludeId: Long, newCategory: String): Int

    @Query("SELECT COUNT(*) FROM transactions WHERE " + RECATEGORIZABLE_FOR_MERCHANT)
    suspend fun countRecategorizableForMerchant(merchantName: String, types: List<String>, excludeId: Long): Int

    /**
     * [merchantName]'s live rows of [types] still in [category], minus loan-linked,
     * split-bill and category-split rows: what learning a category may move.
     */
    @Transaction
    @Query("""
        SELECT id FROM transactions
        WHERE merchant_name = :merchantName COLLATE NOCASE
          AND category = :category
          AND is_deleted = 0
          AND transaction_type IN (:types)
          AND loan_id IS NULL
          AND lent_shares_total IS NULL
          AND id NOT IN (SELECT transaction_id FROM transaction_splits)
    """)
    suspend fun getMovableMerchantRowIds(merchantName: String, category: String, types: List<String>): List<Long>

    /** Moves the rows of [ids] that are still in [from] to [to]; returns the count. */
    @Query("UPDATE transactions SET category = :to, updated_at = strftime('%Y-%m-%dT%H:%M:%f', 'now', 'localtime') WHERE id IN (:ids) AND category = :from")
    suspend fun moveCategory(ids: List<Long>, from: String, to: String): Int

    @Query("UPDATE transactions SET category = :category, updated_at = :updatedAt WHERE id = :transactionId")
    suspend fun updateCategoryById(transactionId: Long, category: String, updatedAt: LocalDateTime)

    /**
     * Money that may have left an account to pay a card's bill between [from] and [to]. Transfers
     * and deleted rows are in it so that a payment the user already dealt with that way still
     * stands for its receipt; CRED's note about a payment isn't the debit itself.
     */
    @Query("""
        SELECT * FROM transactions
        WHERE transaction_type IN ('EXPENSE', 'TRANSFER') AND COALESCE(bank_name, '') != 'CRED'
        AND currency = :currency AND date_time BETWEEN :from AND :to
    """)
    suspend fun getPossibleCardBills(currency: String, from: LocalDateTime, to: LocalDateTime): List<TransactionEntity>

    /** Purchases on [bankName]'s cards between [from] and [to] that spending counts. */
    @Query("""
        SELECT * FROM transactions
        WHERE transaction_type = 'CREDIT' AND is_deleted = 0 AND excluded_from_analytics = 0
        AND bank_name = :bankName AND account_number IS NOT NULL AND currency = :currency AND date_time BETWEEN :from AND :to
    """)
    suspend fun getCardPurchases(bankName: String, currency: String, from: LocalDateTime, to: LocalDateTime): List<TransactionEntity>

    /** A renamed or merged card's bills follow it to its new "bank_last4" key. */
    @Query("UPDATE transactions SET pays_card = :to WHERE pays_card = :from")
    suspend fun movePaysCard(from: String, to: String)

    /** Marks the row as paying [card]'s bill, unless it's marked already. */
    @Query("UPDATE transactions SET pays_card = :card WHERE id = :id AND pays_card IS NULL")
    suspend fun setPaysCard(id: Long, card: String): Int

    @Query("UPDATE transactions SET counts_card_bill = :counts, updated_at = :updatedAt WHERE id = :id")
    suspend fun setCountsCardBill(id: Long, counts: Boolean, updatedAt: LocalDateTime)

    /** Flips only the "don't count" flag; 0 when it already had that value. */
    @Query("UPDATE transactions SET excluded_from_analytics = :excluded, updated_at = :updatedAt WHERE id = :transactionId AND excluded_from_analytics != :excluded")
    suspend fun setExcludedFromAnalytics(transactionId: Long, excluded: Boolean, updatedAt: LocalDateTime): Int

    /**
     * Sets only the reimbursement state (#1389): [status] is a [ReimbursementStatus] name or
     * null, [reimbursedById] the incoming payment that paid it back.
     */
    @Query("UPDATE transactions SET reimbursement_status = :status, reimbursed_by_id = :reimbursedById, updated_at = :updatedAt WHERE id = :transactionId")
    suspend fun setReimbursement(transactionId: Long, status: String?, reimbursedById: Long?, updatedAt: LocalDateTime): Int

    /** A duplicate's card bill mark, and the user's answer to it (#1888), go to the row kept. */
    @Query("""
        UPDATE transactions SET pays_card = (SELECT pays_card FROM transactions WHERE id = :fromId),
            counts_card_bill = (SELECT counts_card_bill FROM transactions WHERE id = :fromId)
        WHERE id = :toId AND pays_card IS NULL
    """)
    suspend fun copyCardBill(fromId: Long, toId: Long)

    /**
     * Soft-deletes a duplicate (#1389): the keeper takes its reimbursement when it has none, and
     * expenses it paid back point at the keeper instead. One transaction, so a cancel can't leave
     * both rows active with the same claim.
     */
    @androidx.room3.Transaction
    suspend fun softDeleteDuplicate(fromId: Long, toId: Long) {
        if (fromId == toId) return
        copyReimbursementIfUnset(fromId, toId)
        repointReimbursedBy(fromId, toId)
        copyCardBill(fromId, toId)
        softDeleteTransaction(fromId)
    }

    @Query(
        """
        UPDATE transactions SET
            reimbursement_status = (SELECT reimbursement_status FROM transactions WHERE id = :fromId),
            reimbursed_by_id = (SELECT reimbursed_by_id FROM transactions WHERE id = :fromId)
        WHERE id = :toId AND reimbursement_status IS NULL
            AND transaction_type IN ('EXPENSE', 'CREDIT')
            AND (SELECT reimbursement_status FROM transactions WHERE id = :fromId) IS NOT NULL
            AND (SELECT reimbursed_by_id FROM transactions WHERE id = :fromId) IS NOT :toId
        """
    )
    suspend fun copyReimbursementIfUnset(fromId: Long, toId: Long)

    @Query("UPDATE transactions SET reimbursed_by_id = :toId WHERE reimbursed_by_id = :fromId AND id != :toId")
    suspend fun repointReimbursedBy(fromId: Long, toId: Long)

    /** Points a restored row at its restored payment; see BackupImporter. */
    @Query("UPDATE transactions SET reimbursed_by_id = :reimbursedById WHERE id = :transactionId")
    suspend fun setReimbursedById(transactionId: Long, reimbursedById: Long?)

    /** Every purchase waiting to be paid back, or paid back (#1389, #1525: linked money back too), newest first. */
    @Transaction
    @Query("SELECT * FROM transactions WHERE (reimbursement_status IS NOT NULL OR refunded_total IS NOT NULL) AND is_deleted = 0 ORDER BY date_time DESC")
    fun observeReimbursables(): Flow<List<TransactionEntity>>

    /** One live transaction as it changes; emits null once it's gone or deleted. */
    @Query("SELECT * FROM transactions WHERE id = :id AND is_deleted = 0")
    fun observeTransaction(id: Long): Flow<TransactionEntity?>

    /** The live payment row an expense links to (#1389); null once it's gone or deleted. */
    @Query("SELECT * FROM transactions WHERE id = :paymentId AND is_deleted = 0")
    fun observeReimbursementPayment(paymentId: Long): Flow<TransactionEntity?>

    /** The expenses that [paymentId] paid back. */
    @Transaction
    @Query("SELECT * FROM transactions WHERE reimbursed_by_id = :paymentId AND is_deleted = 0 ORDER BY date_time DESC")
    fun observeReimbursedBy(paymentId: Long): Flow<List<TransactionEntity>>

    @Query("SELECT COUNT(*) FROM transactions WHERE bank_name = :bankName AND $IN_ACCOUNT_OR_ITS_CARDS AND is_deleted = 0 AND profile_id IS NOT NULL AND profile_id != :profileId")
    suspend fun countExplicitProfileMismatchForAccount(bankName: String, accountLast4: String, profileId: Long): Int

    // Non-deleted transactions still attributed to a bank + account. Used to detect a
    // phantom account left behind after GPay dedup — one with balance rows but no
    // surviving transactions (#456).
    @Query("SELECT COUNT(*) FROM transactions WHERE bank_name = :bankName AND account_number = :accountLast4 AND is_deleted = 0")
    suspend fun countActiveTransactionsForAccount(bankName: String, accountLast4: String): Int

    @Query("UPDATE transactions SET profile_id = :profileId, updated_at = :updatedAt WHERE bank_name = :bankName AND $IN_ACCOUNT_OR_ITS_CARDS AND is_deleted = 0 AND profile_id IS NOT NULL AND profile_id != :profileId")
    suspend fun setProfileForAccountTransactions(bankName: String, accountLast4: String, profileId: Long, updatedAt: LocalDateTime): Int

    @Transaction
    @Query("SELECT DISTINCT currency FROM transactions WHERE is_deleted = 0 ORDER BY currency")
    fun getAllCurrencies(): Flow<List<String>>

    @Transaction
    @Query("SELECT DISTINCT currency FROM transactions WHERE is_deleted = 0 AND date_time BETWEEN :startDate AND :endDate ORDER BY currency")
    fun getCurrenciesForPeriod(startDate: LocalDateTime, endDate: LocalDateTime): Flow<List<String>>

    // Soft delete methods - also clear hash so it doesn't block new inserts with same details
    @Query("UPDATE transactions SET updated_at = strftime('%Y-%m-%dT%H:%M:%f', 'now', 'localtime'), is_deleted = 1, transaction_hash = 'DELETED_' || id || '_' || transaction_hash WHERE id = :transactionId")
    suspend fun softDeleteTransaction(transactionId: Long)

    /** Deleted rows read from an SMS: the backup keeps them so a rescan after a restore can't bring them back (#1690). */
    @Query("SELECT * FROM transactions WHERE is_deleted = 1 AND sms_body IS NOT NULL AND sms_body != ''")
    suspend fun getDeletedSmsTransactions(): List<TransactionEntity>

    // Method to check if transaction exists by hash (including deleted)
    @Query("SELECT * FROM transactions WHERE transaction_hash = :transactionHash LIMIT 1")
    suspend fun getTransactionByHash(transactionHash: String): TransactionEntity?

    @Transaction
    @Query("SELECT * FROM transactions WHERE transaction_hash IN (:transactionHashes)")
    suspend fun getTransactionsByHashes(transactionHashes: List<String>): List<TransactionEntity>

    /**
     * Any stored row for this exact SMS — an active one first, else a
     * soft-deleted one. The raw SMS is the stable identity of a transaction: the
     * hash includes the parsed amount, so it shifts whenever a parser fix changes
     * that amount, and a rescan must still recognise the SMS. (#886)
     */
    @Query(
        """
        SELECT * FROM transactions
        WHERE sms_body = :smsBody
          AND (sms_sender = :smsSender OR (:smsSender IS NULL AND sms_sender IS NULL))
        ORDER BY is_deleted ASC, id ASC
        LIMIT 1
        """
    )
    suspend fun getAnyBySms(smsBody: String, smsSender: String?): TransactionEntity?

    /**
     * A stored row for this SMS at about this time, for messages whose text can
     * repeat ("Paid SAR 12 at Cafe" every morning): same words at another time are
     * another payment, so the time is part of its identity. (#279)
     */
    @Query(
        """
        SELECT * FROM transactions
        WHERE sms_body = :smsBody
          AND (sms_sender = :smsSender OR (:smsSender IS NULL AND sms_sender IS NULL))
          AND date_time BETWEEN :from AND :to
        ORDER BY is_deleted ASC, id ASC
        LIMIT 1
        """
    )
    suspend fun getAnyBySmsBetween(smsBody: String, smsSender: String?, from: LocalDateTime, to: LocalDateTime): TransactionEntity?

    /**
     * Active rows that share their exact SMS with another active row — duplicates
     * left by earlier rescans (#886). Grouped and resolved by the caller. Rows booked
     * from a taught template (#279) are exempt: for them, repeated text is repeated payments.
     */
    @Transaction
    @Query(
        """
        SELECT t.* FROM transactions t
        INNER JOIN (
            SELECT sms_body AS body, IFNULL(sms_sender, '') AS sender FROM transactions
            WHERE is_deleted = 0 AND sms_body IS NOT NULL AND sms_body != ''
              AND transaction_hash NOT LIKE 'taught_%'
            GROUP BY sms_body, IFNULL(sms_sender, '')
            HAVING COUNT(*) > 1
        ) d ON t.sms_body = d.body AND IFNULL(t.sms_sender, '') = d.sender
        WHERE t.is_deleted = 0 AND t.transaction_hash NOT LIKE 'taught_%'
        ORDER BY t.sms_body, t.id
        """
    )
    suspend fun getActiveSmsDuplicateRows(): List<TransactionEntity>

    /**
     * Rewrites only amount and currency, and only while the row is still safe to
     * repair — checked here, at write time, not from an earlier read (#886):
     *  - it still holds the amount being repaired (anything the user saved since
     *    — category, note — is untouched, and a changed amount isn't overwritten)
     *  - it has no category splits or split-bill shares (#346) (they were sized to the old amount)
     *  - it has no money back linked, on either side (#1525): those amounts were sized to it too
     *  - it isn't linked to a loan, unless the currency stays the same (loan
     *    totals sum their linked rows as one currency)
     *  - it holds no goal contributions, unless the currency stays the same (their
     *    shares are in the transaction's currency, #914)
     * @return rows changed: 0 when any of these no longer holds.
     */
    @Query(
        """
        UPDATE transactions
        SET amount = :amount, currency = :currency, updated_at = :now
        WHERE id = :id AND amount = :expectedAmount AND currency = :expectedCurrency
          AND NOT EXISTS (SELECT 1 FROM transaction_splits WHERE transaction_id = :id)
          AND NOT EXISTS (SELECT 1 FROM loan_shares WHERE transaction_id = :id)
          AND NOT EXISTS (SELECT 1 FROM refund_links WHERE purchase_id = :id OR refund_id = :id)
          AND (loan_id IS NULL OR currency = :currency)
          AND (currency = :currency OR NOT EXISTS (SELECT 1 FROM goal_contributions WHERE transaction_id = :id))
        """
    )
    suspend fun repairParsedAmount(
        id: Long,
        amount: Decimal,
        currency: String,
        now: LocalDateTime,
        expectedAmount: Decimal,
        expectedCurrency: String
    ): Int

    /**
     * The subset of [hashes] that already exist (including soft-deleted rows).
     * One query for the whole batch — used by CSV import to dedup a whole file
     * without issuing a per-row lookup.
     */
    @Transaction
    @Query("SELECT transaction_hash, bank_name FROM transactions WHERE transaction_hash IN (:hashes)")
    suspend fun getExistingHashes(hashes: List<String>): List<StoredHash>

    /** The fields a CSV import matches entries on (#1804), for every row dated from [from] to [to]. */
    @Query("SELECT date_time, merchant_name, amount, transaction_type, currency, bank_name, account_number FROM transactions WHERE date_time >= :from AND date_time <= :to")
    suspend fun getImportMatchRows(from: LocalDateTime, to: LocalDateTime): List<ImportMatchRow>

    /**
     * Recent EXPENSE transactions at [merchant] in [currency], at any amount, newest first:
     * what the mark-as-paid sheet picks the payments it offers to link from (#412,
     * [com.pennywiseai.tracker.domain.spending.RecurringCharge.linkCandidates]).
     *
     * Skips phantom rows we created ourselves (`subpay-...`, `autopay-...`
     * transaction hashes) so the user only sees real bank-derived
     * payments to link against, and charges already recorded against a bill.
     * Those are marked recurring, so a charge the user marked recurring by hand
     * is skipped too: nothing tells the two apart.
     */
    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE LOWER(merchant_name) = LOWER(:merchant)
          AND transaction_type = 'EXPENSE'
          AND UPPER(currency) = UPPER(:currency)
          AND is_deleted = 0
          AND is_recurring = 0
          AND date_time >= :since
          AND (transaction_hash NOT LIKE 'subpay-%' AND transaction_hash NOT LIKE 'autopay-%')
        ORDER BY date_time DESC
    """)
    suspend fun findRecentExpensesByMerchant(
        merchant: String,
        currency: String,
        since: LocalDateTime,
    ): List<TransactionEntity>

    @Transaction
    @Query("""
        SELECT * FROM transactions 
        WHERE is_deleted = 0 
        AND date_time BETWEEN :startDate AND :endDate 
        ORDER BY date_time DESC
    """)
    suspend fun getTransactionsBetweenDatesList(
        startDate: LocalDateTime,
        endDate: LocalDateTime
    ): List<TransactionEntity>

    /**
     * Live rows in [startDate]..[endDate] that can move the balance of account [last4] at [bank], in
     * [currency]: the account's own rows and the transfers naming it as the source or the destination.
     * The balance-discrepancy check reads this instead of the whole range, which on a long gap
     * between two snapshots is most of the table (#1477).
     */
    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE is_deleted = 0
        AND date_time BETWEEN :startDate AND :endDate
        AND currency = :currency
        AND (
            (bank_name = :bank AND account_number = :last4)
            OR (transaction_type = 'TRANSFER' AND (to_account = :last4 OR (bank_name = :bank AND from_account = :last4)))
        )
        ORDER BY date_time DESC
    """)
    suspend fun getAccountBalanceWindow(
        startDate: LocalDateTime,
        endDate: LocalDateTime,
        currency: String,
        bank: String,
        last4: String
    ): List<TransactionEntity>

    /** One page of live rows with ids in ([after], [upTo]]: keeps a batch walk to a page in memory, and to the rows there when it began. */
    @Transaction
    @Query("SELECT * FROM transactions WHERE is_deleted = 0 AND id > :after AND id <= :upTo ORDER BY id LIMIT :limit")
    suspend fun getTransactionsPageAfter(after: Long, upTo: Long, limit: Int): List<TransactionEntity>

    @Query("SELECT MAX(id) FROM transactions WHERE is_deleted = 0")
    suspend fun maxLiveTransactionId(): Long?

    @Query("SELECT COUNT(*) FROM transactions WHERE is_deleted = 0")
    suspend fun countLiveTransactions(): Int

    @Query("SELECT MIN(date_time) FROM transactions WHERE is_deleted = 0")
    suspend fun getOldestTransactionDateTime(): LocalDateTime?

    /** An account's rows, newest first; see [TRANSACTIONS_BY_ACCOUNT_SQL]. */
    @Transaction
    @Query(TRANSACTIONS_BY_ACCOUNT_SQL)
    fun getTransactionsByAccount(
        bankName: String,
        accountLast4: String
    ): Flow<List<TransactionEntity>>

    /** [getTransactionsByAccount], read once. */
    @Transaction
    @Query(TRANSACTIONS_BY_ACCOUNT_SQL)
    suspend fun getTransactionsByAccountOnce(
        bankName: String,
        accountLast4: String
    ): List<TransactionEntity>

    /**
     * One-shot, strict-match transactions for an account — only rows explicitly
     * assigned to (bankName, accountLast4), excluding the `account_number IS NULL`
     * "any account at this bank" rows. Used to recompute a manual/cash account's
     * balance as opening + Σ(transactions).
     */
    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE is_deleted = 0
        AND bank_name = :bankName
        AND account_number = :accountLast4
    """)
    suspend fun getTransactionsForAccountStrict(
        bankName: String,
        accountLast4: String
    ): List<TransactionEntity>

    /**
     * TRANSFER transactions touching an account on either side. A standalone transfer
     * is stored once with `from_account` / `to_account` (last-4 only, matching how the
     * transfer balance shift resolves accounts), so a manual account's recompute must
     * pull them by those columns — it doesn't carry the account in `account_number`.
     * A marked pair is two rows with the same from/to; see `utils/TransferPairs.kt`.
     */
    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE is_deleted = 0
        AND transaction_type = 'TRANSFER'
        AND (from_account = :accountLast4 OR to_account = :accountLast4)
    """)
    suspend fun getTransfersForAccount(accountLast4: String): List<TransactionEntity>

    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE transaction_type = 'TRANSFER' AND transfer_pair_id IS NULL
        AND (from_account IS NOT NULL OR to_account IS NOT NULL)
    """)
    suspend fun getUnlinkedTransfers(): List<TransactionEntity>

    @Query("SELECT * FROM transactions WHERE transfer_pair_id = :pairId AND id != :id AND is_deleted = 0 LIMIT 1")
    suspend fun getLivePairPartner(pairId: String, id: Long): TransactionEntity?

    /** Every row of a marked pair, one in the trash included: restored later, it must not come back as half a pair. */
    @Query("SELECT * FROM transactions WHERE transfer_pair_id = :pairId")
    suspend fun getPairLegs(pairId: String): List<TransactionEntity>

    @Query("UPDATE transactions SET transfer_pair_id = :pairId WHERE id IN (:ids)")
    suspend fun linkTransferPair(pairId: String, ids: List<Long>)

    /** Sets [ids]' counts_as_spending and counts_as_investment from their type and destination; call after writing either. */
    @Query(COUNTS_AS_SPENDING_SQL + " WHERE id IN (:ids)")
    suspend fun refreshCountsAsSpending(ids: List<Long>)

    /** [refreshCountsAsSpending] for every row that is or was flagged: after an account's type changes, or a restore. */
    @Query(REFRESH_ALL_COUNTS_SQL)
    suspend fun refreshAllCountsAsSpending()

    /** Flags the transfers into one account from scratch: its type was just changed, so even a row
     * whose source account has no balance row (a card) must follow the new type. */
    @Query(COUNTS_AS_SPENDING_SQL + " WHERE to_bank_name = :bankName AND to_account = :accountLast4")
    suspend fun refreshCountsAsSpendingInto(bankName: String, accountLast4: String)

    /**
     * Total transactions on an account, including soft-deleted ones. Used by
     * the account-merge confirmation dialog (#368) — must match
     * [mergeAccountTransactions]'s WHERE clause exactly, otherwise the dialog
     * would under-report the actual number of rows about to be moved for an
     * irreversible operation.
     */
    @Query("""
        SELECT COUNT(*) FROM transactions
        WHERE bank_name = :bankName
          AND account_number = :accountLast4
    """)
    suspend fun countByAccount(bankName: String, accountLast4: String): Int

    /**
     * Bulk re-target every transaction on [sourceBankName]/[sourceAccountLast4]
     * to [targetBankName]/[targetAccountLast4]. Used by the account-merge
     * feature (#368). Returns the row count actually updated.
     *
     * Includes soft-deleted rows on purpose: if the source account is
     * about to be removed, any trashed transactions on it would otherwise
     * orphan-point at an account that no longer exists, breaking a
     * future "restore from trash" flow.
     */
    @Query("""
        UPDATE transactions
        SET bank_name = :targetBankName,
            account_number = :targetAccountLast4,
            updated_at = :updatedAt
        WHERE bank_name = :sourceBankName
          AND account_number = :sourceAccountLast4
    """)
    suspend fun mergeAccountTransactions(
        sourceBankName: String,
        sourceAccountLast4: String,
        targetBankName: String,
        targetAccountLast4: String,
        updatedAt: LocalDateTime
    ): Int

    /** Select bank-owned legs, including manual destinations and paired legacy SMS rows. */
    @Transaction
    @Query("""
        WITH owned AS (
            SELECT * FROM transactions
            WHERE (bank_name = :bankName AND account_number = :sourceAccountLast4)
               OR id IN (SELECT transaction_id FROM account_balances
                         WHERE bank_name = :bankName AND account_last4 = :sourceAccountLast4)
        )
        SELECT DISTINCT candidate.id FROM transactions candidate
        WHERE (candidate.from_account = :sourceAccountLast4 OR candidate.to_account = :sourceAccountLast4)
          AND ((candidate.from_account = :sourceAccountLast4 AND candidate.from_bank_name = :bankName)
               OR (candidate.to_account = :sourceAccountLast4 AND candidate.to_bank_name = :bankName)
               OR candidate.id IN (SELECT id FROM owned)
               OR EXISTS (
                   SELECT 1 FROM owned seed
                   WHERE seed.transaction_type = 'TRANSFER' AND candidate.transaction_type = 'TRANSFER'
                     AND seed.reference IS NOT NULL AND TRIM(seed.reference) != ''
                     AND candidate.reference = seed.reference
                     AND candidate.currency = seed.currency AND CAST(candidate.amount AS REAL) = CAST(seed.amount AS REAL)
                     AND candidate.from_account IS seed.from_account AND candidate.to_account IS seed.to_account
                     AND julianday(candidate.date_time) BETWEEN julianday(seed.date_time, '-5 minutes') AND julianday(seed.date_time, '+5 minutes')
               ))
    """)
    suspend fun getAccountTransferLegRefIds(bankName: String, sourceAccountLast4: String): List<Long>

    @Query("""
        UPDATE transactions
        SET from_account = CASE WHEN from_account = :sourceAccountLast4 AND (from_bank_name IS NULL OR from_bank_name = :sourceBankName) THEN :targetAccountLast4 ELSE from_account END,
            to_account = CASE WHEN to_account = :sourceAccountLast4 AND (to_bank_name IS NULL OR to_bank_name = :sourceBankName) THEN :targetAccountLast4 ELSE to_account END,
            from_bank_name = CASE WHEN from_account = :sourceAccountLast4 AND (from_bank_name IS NULL OR from_bank_name = :sourceBankName) THEN :targetBankName ELSE from_bank_name END,
            to_bank_name = CASE WHEN to_account = :sourceAccountLast4 AND (to_bank_name IS NULL OR to_bank_name = :sourceBankName) THEN :targetBankName ELSE to_bank_name END,
            updated_at   = :updatedAt
        WHERE (from_account = :sourceAccountLast4 OR to_account = :sourceAccountLast4)
          AND id IN (:transactionIds)
    """)
    suspend fun retargetTransferLegRefs(
        transactionIds: List<Long>,
        sourceBankName: String,
        targetBankName: String,
        sourceAccountLast4: String,
        targetAccountLast4: String,
        updatedAt: LocalDateTime
    ): Int

    /**
     * Names a transfer's destination as the user's account at [bankName], once the transfer
     * moved that account's balance (SmsTransferLinker). Only a side that named no bank.
     */
    @Query("""
        UPDATE transactions SET to_bank_name = :bankName, to_account = :accountLast4, updated_at = :updatedAt
        WHERE id = :id AND to_bank_name IS NULL
    """)
    suspend fun setTransferToSide(id: Long, bankName: String, accountLast4: String, updatedAt: LocalDateTime): Int

    /** [setTransferToSide] for the transfer's source. */
    @Query("""
        UPDATE transactions SET from_bank_name = :bankName, from_account = :accountLast4, updated_at = :updatedAt
        WHERE id = :id AND from_bank_name IS NULL
    """)
    suspend fun setTransferFromSide(id: Long, bankName: String, accountLast4: String, updatedAt: LocalDateTime): Int

    /**
     * Undoes [setTransferToSide] / [setTransferFromSide] for the side naming [bankName] /
     * [accountLast4], once that account's own SMS for the same money arrived: the side
     * names the account by its last 4 only again, as the transfer no longer moves it.
     */
    @Query("""
        UPDATE transactions SET
            to_bank_name = CASE WHEN to_bank_name = :bankName AND to_account = :accountLast4 THEN NULL ELSE to_bank_name END,
            from_bank_name = CASE WHEN from_bank_name = :bankName AND from_account = :accountLast4 THEN NULL ELSE from_bank_name END,
            updated_at = :updatedAt
        WHERE id = :id
    """)
    suspend fun clearTransferSide(id: Long, bankName: String, accountLast4: String, updatedAt: LocalDateTime): Int

    /** The live rows filed under the account and dated from [from] to [to], inclusive. */
    @Query("""
        SELECT * FROM transactions
        WHERE bank_name = :bankName AND account_number = :accountLast4 AND is_deleted = 0
        AND date_time BETWEEN :from AND :to
    """)
    suspend fun getAccountRowsBetween(
        bankName: String,
        accountLast4: String,
        from: LocalDateTime,
        to: LocalDateTime
    ): List<TransactionEntity>

    /** Whether a live SMS row is filed under the account: it is one an SMS keeps, not one kept by hand. */
    @Query("""
        SELECT EXISTS(SELECT 1 FROM transactions
        WHERE bank_name = :bankName AND account_number = :accountLast4 AND is_deleted = 0 AND sms_body IS NOT NULL)
    """)
    suspend fun hasSmsRowsOn(bankName: String, accountLast4: String): Boolean

    /**
     * Live unpaired SMS transfers at [bankName] dated from [from] to [to] with a side that
     * names no bank: the ones whose far side SmsTransferLinker left unmoved.
     */
    @Query("""
        SELECT * FROM transactions
        WHERE is_deleted = 0 AND transaction_type = 'TRANSFER' AND transfer_pair_id IS NULL
        AND sms_body IS NOT NULL AND bank_name = :bankName
        AND (to_bank_name IS NULL OR from_bank_name IS NULL)
        AND date_time BETWEEN :from AND :to
    """)
    suspend fun getUnlinkedSmsTransfersAt(
        bankName: String,
        from: LocalDateTime,
        to: LocalDateTime
    ): List<TransactionEntity>

    /**
     * Live unpaired SMS transfers dated from [from] to [to] whose source or destination
     * names the account with its bank: the ones that may have moved it as their far side.
     */
    @Query("""
        SELECT * FROM transactions
        WHERE is_deleted = 0 AND transaction_type = 'TRANSFER' AND transfer_pair_id IS NULL
        AND sms_body IS NOT NULL
        AND ((to_bank_name = :bankName AND to_account = :accountLast4)
            OR (from_bank_name = :bankName AND from_account = :accountLast4))
        AND date_time BETWEEN :from AND :to
    """)
    suspend fun getSmsTransfersNaming(
        bankName: String,
        accountLast4: String,
        from: LocalDateTime,
        to: LocalDateTime
    ): List<TransactionEntity>

    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE reference = :reference
        AND is_deleted = 0
        ORDER BY date_time ASC
    """)
    suspend fun getTransactionsByReference(reference: String): List<TransactionEntity>

    // Amounts are stored as text with their scale ("640.00"), so these lookups compare them
    // as numbers: an SMS stating "640" has to find the row another wrote as "640.00" (#1548).
    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE is_deleted = 0
        AND reference = :reference
        AND CAST(amount AS REAL) = CAST(:amount AS REAL)
        AND (transaction_type = :transactionType OR transfer_pair_id IS NOT NULL)
        AND currency = :currency
        AND date_time BETWEEN :startDate AND :endDate
        AND (:accountNumber IS NULL OR account_number = :accountNumber OR account_number IS NULL)
        ORDER BY date_time ASC
    """)
    suspend fun findPotentialDuplicatesByReference(
        reference: String,
        amount: Decimal,
        transactionType: TransactionType,
        currency: String,
        accountNumber: String?,
        startDate: LocalDateTime,
        endDate: LocalDateTime
    ): List<TransactionEntity>

    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE is_deleted = 0
        AND reference GLOB '[0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9]'
        ORDER BY reference ASC, date_time ASC
    """)
    suspend fun findPotentialDuplicatesByReference(): List<TransactionEntity>

    /**
     * [getTransactionByAmountAndDate] including rows the user deleted: a charge
     * deleted after a notification booked it must still block the matching SMS
     * on a rescan, or it comes back.
     */
    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE CAST(amount AS REAL) = CAST(:amount AS REAL)
        AND date_time BETWEEN :dateStart AND :dateEnd
    """)
    suspend fun getTransactionByAmountAndDateIncludingDeleted(
        amount: Decimal,
        dateStart: LocalDateTime,
        dateEnd: LocalDateTime
    ): List<TransactionEntity>

    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE is_deleted = 0
        AND CAST(amount AS REAL) = CAST(:amount AS REAL)
        AND date_time BETWEEN :dateStart AND :dateEnd
    """)
    suspend fun getTransactionByAmountAndDate(
        amount: Decimal,
        dateStart: LocalDateTime,
        dateEnd: LocalDateTime
    ): List<TransactionEntity>

    /**
     * Live rows of [types] in [currency] from [from] up to (not including)
     * [before], newest first, minus [excludeId]: the history a repeat-charge
     * check scans. Merchant and amount compare loosely, so that's done by the
     * caller.
     */
    @Transaction
    @Query("""
        SELECT * FROM transactions
        WHERE is_deleted = 0
          AND currency = :currency
          AND transaction_type IN (:types)
          AND date_time >= :from
          AND date_time < :before
          AND id != :excludeId
        ORDER BY date_time DESC
    """)
    suspend fun getChargesInCurrencyBetween(
        currency: String,
        types: List<String>,
        from: LocalDateTime,
        before: LocalDateTime,
        excludeId: Long
    ): List<TransactionEntity>

    /**
     * Merchants the bank itself has charged for a subscription in [currency]:
     * live rows matched as recurring that came from an SMS or bank alert. Manual
     * entries and in-app "mark paid" rows carry no `sms_body`.
     */
    @Transaction
    @Query("SELECT DISTINCT merchant_name FROM transactions WHERE is_deleted = 0 AND is_recurring = 1 AND sms_body IS NOT NULL AND currency = :currency")
    suspend fun getBankChargedRecurringMerchants(currency: String): List<String>
}

private const val RECATEGORIZABLE_FOR_MERCHANT = """
    TRIM(merchant_name) = TRIM(:merchantName) COLLATE NOCASE
    AND id != :excludeId
    AND is_deleted = 0
    AND transaction_type IN (:types)
    AND loan_id IS NULL
    AND lent_shares_total IS NULL
    AND id NOT IN (SELECT transaction_id FROM transaction_splits)
"""

/** A stored row's hash and bank. See [TransactionDao.getExistingHashes]. */
data class MissingAccountCount(val bankName: String, val count: Int)

data class StoredHash(
    @androidx.room3.ColumnInfo(name = "transaction_hash") val hash: String,
    @androidx.room3.ColumnInfo(name = "bank_name") val bankName: String?,
)

/** See [TransactionDao.getImportMatchRows]. */
data class ImportMatchRow(
    @androidx.room3.ColumnInfo(name = "date_time") val dateTime: LocalDateTime,
    @androidx.room3.ColumnInfo(name = "merchant_name") val merchantName: String,
    val amount: Decimal,
    @androidx.room3.ColumnInfo(name = "transaction_type") val transactionType: com.pennywiseai.tracker.data.database.entity.TransactionType,
    val currency: String,
    @androidx.room3.ColumnInfo(name = "bank_name") val bankName: String?,
    @androidx.room3.ColumnInfo(name = "account_number") val accountNumber: String?,
)
