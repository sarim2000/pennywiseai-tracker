package com.pennywiseai.tracker.data.ledger

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import java.time.Duration

/**
 * How a transfer row reads from one account's point of view.
 *
 * A manual transfer is one row filed under its source account (`bank_name` /
 * `account_number`), with the target only in `to_bank_name` / `to_account`. The
 * account lists also show it under the target, so the row needs to know which
 * side the viewed account is on to sign its amount.
 *
 * An account is named by its key `"${bankName}_${accountLast4}"`, the same key the
 * Transactions screen's account filter uses.
 */
object TransferRows {

    fun accountKey(bankName: String, accountLast4: String): String = "${bankName}_$accountLast4"

    /**
     * An unpaired transfer that names the account [key] as its target or its source,
     * matched on the exact bank and last 4. Manual and SMS-created rows are treated the
     * same; a side with no bank name (a plain parsed SMS transfer) never matches.
     * Mirrors the second half of [com.pennywiseai.tracker.data.database.dao.TRANSACTIONS_BY_ACCOUNT_SQL].
     */
    fun isStandaloneTransferFor(transaction: TransactionEntity, key: String): Boolean {
        if (transaction.transactionType != TransactionType.TRANSFER) return false
        if (transaction.transferPairId != null) return false
        return sideKey(transaction.toBankName, transaction.toAccount) == key ||
            sideKey(transaction.fromBankName, transaction.fromAccount) == key
    }

    /**
     * [isStandaloneTransferFor] when the account has no row of its own for the same money
     * in [all] ([hasOwnRowFor]), so a transfer isn't listed next to its own SMS row.
     */
    fun isListedUnder(transaction: TransactionEntity, key: String, all: Iterable<TransactionEntity>): Boolean =
        isStandaloneTransferFor(transaction, key) && !hasOwnRowFor(transaction, key, all)

    /**
     * Whether the account [key] has its own live row for the money of [transfer]: filed
     * under it, same amount and currency, within [MATCH_WINDOW], money in when the account
     * is the target (INCOME or a TRANSFER) and money out when it is the source (EXPENSE or
     * a TRANSFER). Mirrors the NOT EXISTS in
     * [com.pennywiseai.tracker.data.database.dao.TRANSACTIONS_BY_ACCOUNT_SQL]; change both together.
     */
    fun hasOwnRowFor(transfer: TransactionEntity, key: String, all: Iterable<TransactionEntity>): Boolean {
        val isTarget = sideKey(transfer.toBankName, transfer.toAccount) == key
        val isSource = sideKey(transfer.fromBankName, transfer.fromAccount) == key
        return all.any { own ->
            !own.isDeleted &&
                "${own.bankName}_${own.accountNumber}" == key &&
                own.currency == transfer.currency &&
                own.amount.compareTo(transfer.amount) == 0 &&
                Duration.between(own.dateTime, transfer.dateTime).abs() <= MATCH_WINDOW &&
                ((isTarget && own.transactionType in MONEY_IN) || (isSource && own.transactionType in MONEY_OUT))
        }
    }

    private val MONEY_IN = setOf(TransactionType.INCOME, TransactionType.TRANSFER)
    private val MONEY_OUT = setOf(TransactionType.EXPENSE, TransactionType.TRANSFER)

    private fun sideKey(bankName: String?, account: String?): String? =
        if (bankName == null || account == null) null else accountKey(bankName, account)

    /**
     * Whether a row's balance-after (the balance its SMS stated) is the balance of the
     * account [viewedKey], so it can show in that account's list. A transfer listed
     * under the other side only (see [isStandaloneTransferFor]) carries the filing
     * account's balance, not the viewed one's. Always true with no account in view,
     * and for any row that isn't a transfer.
     */
    fun balanceAfterBelongsTo(transaction: TransactionEntity, viewedKey: String?): Boolean {
        if (viewedKey == null || transaction.transactionType != TransactionType.TRANSFER) return true
        val bank = transaction.bankName ?: return false
        // A row with no account is filed under its whole bank, as the account list reads it.
        val account = transaction.accountNumber ?: return viewedKey.startsWith("${bank}_")
        return accountKey(bank, account) == viewedKey
    }

    /**
     * The sign of a transfer's amount in the list of the account [viewedKey]:
     * "+" when money arrives there, "-" when it leaves, "" with no account in
     * view, for any other row, or when the account is on both sides.
     */
    fun transferSign(transaction: TransactionEntity, viewedKey: String?): String {
        if (viewedKey == null || transaction.transactionType != TransactionType.TRANSFER) return ""
        val toAccount = transaction.toAccount
        val fromAccount = transaction.fromAccount
        // A side with no bank (a parsed SMS) may be the account the row is filed under:
        // its last 4 says so. When the filed account's last 4 is on both bankless sides,
        // the data doesn't say which way the money went, so neither side is assumed.
        val filedIsTo = transaction.toBankName == null && toAccount != null && toAccount == transaction.accountNumber
        // A source the SMS mapper stamped as the filed account (#1742) is it too: a bankless
        // target sharing the last 4 is then another account.
        val filedIsFrom = fromAccount != null && fromAccount == transaction.accountNumber &&
            (transaction.fromBankName == null ||
                (transaction.ownLegStamped && transaction.fromBankName == transaction.bankName))
        val toBank = transaction.toBankName ?: transaction.bankName.takeIf { filedIsTo && !filedIsFrom }
        val isTarget = toBank != null && toAccount != null && accountKey(toBank, toAccount) == viewedKey
        // With no source bank, the source is taken to be the account the row is filed
        // under (a parsed outgoing SMS), but not when that account is already the target:
        // an incoming SMS's unknown source may share its last 4.
        val fromBank = transaction.fromBankName ?: transaction.bankName.takeIf { !isTarget && !(filedIsTo && filedIsFrom) }
        val isSource = fromBank != null && fromAccount != null && accountKey(fromBank, fromAccount) == viewedKey
        return when {
            isTarget && !isSource -> "+"
            isSource && !isTarget -> "-"
            else -> ""
        }
    }

    /**
     * "Transfer ••5202 → ••0100" (source → target) for a transfer with both
     * accounts set, or null otherwise. [transferWord] is the translated
     * "Transfer". The arrow is the same "→" as `txn_item_transfer_to`; when the
     * title reads right to left it is "←", so it still points from source to target
     * in reading order. That follows the title's own first strong character, which is
     * how the text is laid out, not the system's layout direction: an untranslated
     * English title on an RTL system still reads left to right. Each account label sits in its own first-strong isolate
     * so its dots and digits stay together. A blank last 4 (a Cash wallet saved
     * without a number) is named by its bank instead.
     *
     * Null for a marked pair's leg too: both legs carry the same from/to, so they
     * keep their per-leg titles ("Transfer → ••0100" / "Transfer from ••5202") and
     * don't read as duplicate rows in the unfiltered list.
     */
    fun routeTitle(transaction: TransactionEntity, transferWord: String): String? {
        if (transaction.transactionType != TransactionType.TRANSFER) return null
        if (transaction.transferPairId != null) return null
        val from = transaction.fromAccount ?: return null
        val to = transaction.toAccount ?: return null
        val fromLabel = accountLabel(from, transaction.fromBankName ?: transaction.bankName)
        val toLabel = accountLabel(to, transaction.toBankName)
        val arrow = if (readsRtl(transferWord)) "←" else "→"
        return "$transferWord ${isolate(fromLabel)} $arrow ${isolate(toLabel)}"
    }

    private fun readsRtl(s: String): Boolean {
        val strong = s.firstNotNullOfOrNull {
            Character.getDirectionality(it).takeIf { d -> d in STRONG_DIRECTIONS }
        }
        return strong != null && strong != Character.DIRECTIONALITY_LEFT_TO_RIGHT
    }

    private val STRONG_DIRECTIONS = setOf(
        Character.DIRECTIONALITY_LEFT_TO_RIGHT,
        Character.DIRECTIONALITY_RIGHT_TO_LEFT,
        Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC,
    )

    private fun accountLabel(account: String, bankName: String?): String =
        shortAccount(account)?.let { "••$it" } ?: bankName.orEmpty()

    /**
     * The last 4 of [account] for a title, or null when it has none to show: a blank
     * identifier, or the marker a wallet without a number is saved under, which would
     * otherwise read "••LLET". Such an account is named by its bank instead.
     */
    fun shortAccount(account: String): String? =
        account.takeUnless { it == AccountBalanceEntity.WALLET_ACCOUNT_MARKER }?.takeLast(4)?.takeIf { it.isNotBlank() }

    /** First-strong isolate (FSI…PDI). */
    private fun isolate(s: String): String = "\u2068$s\u2069"
}
