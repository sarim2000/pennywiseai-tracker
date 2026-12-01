package com.pennywiseai.tracker.data.ledger

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType

/**
 * How a transfer row reads from one account's point of view.
 *
 * A manual transfer is one row filed under its source account (`bank_name` /
 * `account_number`), with the target only in `to_bank_name` / `to_account`. The
 * account lists also show it under the target.
 *
 * An account is named by its key `"${bankName}_${accountLast4}"`, the same key the
 * Transactions screen's account filter uses.
 */
object TransferRows {

    fun accountKey(bankName: String, accountLast4: String): String = "${bankName}_$accountLast4"

    /**
     * A manual, unpaired transfer into the account [key], matched on the exact
     * target bank and last 4. SMS transfers and rows with no target bank never
     * match. Mirrors the second half of [com.pennywiseai.tracker.data.database.dao.TRANSACTIONS_BY_ACCOUNT_SQL].
     */
    fun isManualTransferInto(transaction: TransactionEntity, key: String): Boolean {
        if (transaction.transactionType != TransactionType.TRANSFER) return false
        if (transaction.smsBody != null || transaction.transferPairId != null) return false
        val toBank = transaction.toBankName ?: return false
        val toAccount = transaction.toAccount ?: return false
        return accountKey(toBank, toAccount) == key
    }
}
