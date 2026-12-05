package com.pennywiseai.tracker.data.ledger

import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.mapper.isMovedFrom
import com.pennywiseai.parser.core.TransactionType as ParsedType

/**
 * A transfer SMS reports on one account (its own) and names it as the transfer's
 * "from" or "to" side, by last 4 only. This marks that side as the SMS account: its
 * bank, and its number as merged (a short mask the user merged into a 4-digit
 * account). The marked side is what moves the own account by direction, and what
 * delete and edit later take back (see `AccountBalanceRepository.shiftTransferLeg`).
 *
 * Left as it is unless the parser typed the SMS a transfer, it isn't a card's, and
 * the row is still an unpaired transfer on the SMS's own account (no rule moved it).
 * A side a rule set (it names a bank, or another number) is never overwritten, and
 * nothing is marked when the own account is both sides or neither.
 */
internal fun TransactionEntity.withSmsTransferSides(
    parsed: ParsedTransaction,
    resolveSuffix: (bank: String, currency: String, suffix: String) -> String
): TransactionEntity {
    if (parsed.type != ParsedType.TRANSFER || parsed.isFromCard) return this
    if (transactionType != TransactionType.TRANSFER || transferPairId != null || isMovedFrom(parsed)) return this
    val bank = bankName ?: return this
    val own = accountNumber ?: return this
    val from = fromAccount?.takeIf { fromBankName == null && it == parsed.fromAccount }
        ?.let { resolveSuffix(bank, currency, it) }
    val to = toAccount?.takeIf { toBankName == null && it == parsed.toAccount }
        ?.let { resolveSuffix(bank, currency, it) }
    val isFrom = from == own
    val isTo = to == own
    return when {
        isFrom && !isTo -> copy(fromAccount = from, fromBankName = bank)
        isTo && !isFrom -> copy(toAccount = to, toBankName = bank)
        else -> this
    }
}

/**
 * How this unpaired transfer row moves its own account: EXPENSE when the account is
 * its source, INCOME when its destination, null when it's both, neither, or a side
 * names it by last 4 only. Unlike [ledgerType]'s paired legs, a side counts only
 * with the account's bank, as [withSmsTransferSides] marks it.
 */
internal fun TransactionEntity.ownTransferLegType(): TransactionType? {
    if (transactionType != TransactionType.TRANSFER || transferPairId != null) return null
    val bank = bankName ?: return null
    val own = accountNumber ?: return null
    val isFrom = fromBankName == bank && fromAccount == own
    val isTo = toBankName == bank && toAccount == own
    return when {
        isFrom && !isTo -> TransactionType.EXPENSE
        isTo && !isFrom -> TransactionType.INCOME
        else -> null
    }
}

/**
 * The type a transfer SMS moves its own account's balance by, or null to keep the
 * type the save already uses. Only for an SMS the parser typed a transfer ([smsType])
 * that is still saved as one ([savedType], after rules), off an account, not a card.
 */
internal fun TransactionEntity.smsTransferBalanceType(
    smsType: ParsedType,
    savedType: ParsedType,
    isFromCard: Boolean
): TransactionType? =
    if (smsType == ParsedType.TRANSFER && savedType == ParsedType.TRANSFER && !isFromCard) ownTransferLegType() else null
