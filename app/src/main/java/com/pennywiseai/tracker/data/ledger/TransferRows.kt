package com.pennywiseai.tracker.data.ledger

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType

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
        val filedIsFrom = transaction.fromBankName == null && fromAccount != null && fromAccount == transaction.accountNumber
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
     * "Transfer". The arrow is the same "→" as `txn_item_transfer_to`; in a
     * right-to-left layout it is "←", so it still points from source to target
     * in reading order. Each account label sits in its own first-strong isolate
     * so its dots and digits stay together. A blank last 4 (a Cash wallet saved
     * without a number) is named by its bank instead.
     *
     * Null for a marked pair's leg too: both legs carry the same from/to, so they
     * keep their per-leg titles ("Transfer → ••0100" / "Transfer from ••5202") and
     * don't read as duplicate rows in the unfiltered list.
     */
    fun routeTitle(transaction: TransactionEntity, transferWord: String, rtl: Boolean): String? {
        if (transaction.transactionType != TransactionType.TRANSFER) return null
        if (transaction.transferPairId != null) return null
        val from = transaction.fromAccount ?: return null
        val to = transaction.toAccount ?: return null
        val fromLabel = accountLabel(from, transaction.fromBankName ?: transaction.bankName)
        val toLabel = accountLabel(to, transaction.toBankName)
        val arrow = if (rtl) "←" else "→"
        return "$transferWord ${isolate(fromLabel)} $arrow ${isolate(toLabel)}"
    }

    private fun accountLabel(account: String, bankName: String?): String {
        val last4 = account.takeLast(4)
        return if (last4.isBlank()) bankName.orEmpty() else "••$last4"
    }

    /** First-strong isolate (FSI…PDI). */
    private fun isolate(s: String): String = "\u2068$s\u2069"
}
