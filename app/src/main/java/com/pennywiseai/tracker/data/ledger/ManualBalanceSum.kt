package com.pennywiseai.tracker.data.ledger

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import java.math.BigDecimal

/**
 * The signed sum a manual account's balance is derived from (opening + this), over
 * rows already read: [direct] the account's own live rows, [transfers] the live
 * transfers naming its last 4. Only rows [counts] keeps add in. Direct rows: INCOME +,
 * anything else −. A standalone transfer moves its named legs; a marked pair's leg
 * moves only its own account. Shared by AccountBalanceRepository and MIGRATION_73_74,
 * so both read a row the same way.
 */
fun signedAccountSum(
    bankName: String,
    accountLast4: String,
    direct: List<TransactionEntity>,
    transfers: List<TransactionEntity>,
    counts: (TransactionEntity) -> Boolean
): BigDecimal {
    var sum = direct
        .filter { it.transactionType != TransactionType.TRANSFER && counts(it) }
        .fold(BigDecimal.ZERO) { acc, tx ->
            if (tx.transactionType == TransactionType.INCOME) acc + tx.amount else acc - tx.amount
        }
    for (tx in transfers.filter(counts)) {
        if (tx.isPairedTransferLeg) {
            if (tx.bankName == bankName && tx.accountNumber == accountLast4) {
                when (tx.ledgerType()) {
                    TransactionType.INCOME -> sum += tx.amount
                    TransactionType.EXPENSE -> sum -= tx.amount
                    else -> Unit
                }
            }
            continue
        }
        if (tx.toAccount == accountLast4 && (tx.toBankName == null || tx.toBankName == bankName)) sum += tx.amount
        if (tx.fromAccount == accountLast4 && (tx.fromBankName == null || tx.fromBankName == bankName)) sum -= tx.amount
    }
    return sum
}

/**
 * Money moved into the account less money moved out, over the [transfers] that name it. For an
 * investment account (#1799) this and [com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity.investedBase]
 * are what was put in; any other row on it (a dividend, a charge) is part of its gain.
 */
fun netTransfersInto(
    bankName: String,
    accountLast4: String,
    currency: String,
    transfers: List<TransactionEntity>
): BigDecimal = signedAccountSum(
    bankName, accountLast4, direct = emptyList(),
    transfers = transfers.filter { it.transactionType == TransactionType.TRANSFER }
) { it.currency == currency }

/**
 * Whether an account's balance is derived (opening + its transactions) rather than read from
 * snapshots: it has an OPENING anchor ([opening], its earliest), or, from before that model,
 * its [latest] row is user-entered and it has no SMS balance ([hasSmsBalances]). Cards and loans
 * never are: spending raises what's owed, which the income-positive sum would get backwards.
 */
inline fun isManualLedger(
    opening: AccountBalanceEntity?,
    latest: AccountBalanceEntity?,
    hasSmsBalances: () -> Boolean,
): Boolean {
    if (opening != null) return !opening.isLiability
    if (latest == null || latest.sourceType != AccountBalanceRepository.SOURCE_MANUAL || latest.isLiability) return false
    // An SMS account with a one-off "Update balance" (latest row MANUAL) stays SMS-tracked. (Greptile #487)
    return !hasSmsBalances()
}
