package com.pennywiseai.tracker.data.ledger

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.rules.signedAccountSum
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import java.math.BigDecimal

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
