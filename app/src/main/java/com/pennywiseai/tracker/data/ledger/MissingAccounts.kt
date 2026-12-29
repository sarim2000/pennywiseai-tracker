package com.pennywiseai.tracker.data.ledger

import com.pennywiseai.parser.core.bank.BankParserFactory
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.statement.isStatementSender

/**
 * Payments read from a bank message that named no account (#801). They're asked about only
 * when the user has an account at that bank to pick. A wallet that never states a number is
 * one account already, so its payments aren't missing anything.
 */
object MissingAccounts {
    /** Stands for "no account" where the Transactions list takes an account key. */
    const val FILTER_KEY = "?"

    /** Stands for the number of an account a balance message didn't name. */
    const val UNKNOWN_NUMBER = "XXXX"

    /** An account a payment can be put on: it has a number, and isn't a numberless wallet's row. */
    fun isPickable(accountLast4: String): Boolean =
        accountLast4.isNotBlank() && accountLast4 != AccountBalanceEntity.WALLET_ACCOUNT_MARKER &&
            accountLast4 != UNKNOWN_NUMBER

    /** The banks to ask about, from the listed accounts' `"${bankName}_${accountLast4}"` keys. */
    fun banks(accountKeys: Collection<String>): Set<String> =
        accountKeys.groupBy({ it.substringBeforeLast('_') }, { it.substringAfterLast('_') })
            .filter { (bank, numbers) ->
                AccountBalanceEntity.WALLET_ACCOUNT_MARKER !in numbers && numbers.any(::isPickable) &&
                    BankParserFactory.getParserByName(bank)?.isMobileWallet() != true
            }.keys

    /** The same rows [com.pennywiseai.tracker.data.database.dao.TransactionDao.observeMissingAccountCounts] counts. */
    fun isMissing(transaction: TransactionEntity, banks: Set<String>): Boolean =
        transaction.accountNumber.isNullOrBlank() && transaction.smsBody != null && !transaction.isDeleted &&
            transaction.smsSender?.let(::isStatementSender) != true &&
            transaction.transactionType != TransactionType.TRANSFER && transaction.bankName in banks
}
