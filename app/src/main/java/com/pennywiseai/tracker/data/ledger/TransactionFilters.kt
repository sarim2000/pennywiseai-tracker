package com.pennywiseai.tracker.data.ledger

import com.pennywiseai.shared.domain.money.MinorUnits
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionWithSplits
import com.pennywiseai.tracker.data.database.rules.isPairedTransferLeg
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Single source of truth for "how much of this transaction counts toward a
 * total?" (Home, Analytics, Budgets, widgets, AI summaries, webhooks).
 *
 * - Flagged `excludedFromAnalytics`: nothing, a deliberate opt-out (#451).
 * - Not linked to a loan: the whole amount.
 * - Linked to a loan: only the part that isn't the loan. Lending ₹1,000 in full
 *   counts nothing, but a ₹1,000 dinner where ₹400 was lent counts your ₹600,
 *   and ₹500 back on a ₹130 loan counts the extra ₹370 (#831). Before, any
 *   loan-linked row dropped out whole and that remainder vanished.
 * - Split with other people (#346): only your part. Their shares
 *   ([TransactionEntity.lentSharesTotal], the sum of its loan shares) are
 *   money owed to you under Loans, not your spend.
 * - Money back (#1525): a purchase counts less what came back for it
 *   ([TransactionEntity.refundedTotal]), in its own month, and the incoming
 *   rows that paid it back count only their unlinked part
 *   ([TransactionEntity.refundLinkedTotal]). Balances aren't totals: they
 *   still move by the full amounts.
 *
 * Screen-specific conditions (expense-only, date range, category, ...) are
 * layered on by the caller; this only covers the universal rules (#800).
 */
fun TransactionEntity.countedAmount(): BigDecimal {
    if (excludedFromAnalytics) return BigDecimal.ZERO
    val loanPart = if (loanId == null) BigDecimal.ZERO else loanContribution ?: amount
    val sharesPart = lentSharesTotal ?: BigDecimal.ZERO
    val moneyBack = (refundedTotal ?: BigDecimal.ZERO) + (refundLinkedTotal ?: BigDecimal.ZERO)
    return (amount - loanPart - sharesPart - moneyBack).coerceAtLeast(BigDecimal.ZERO)
}

/**
 * The type totals count this transaction as. A transfer into a Loan account is an EMI (#1830):
 * it lowers what's owed but is money spent. One into an Investment account, a SIP say (#1799),
 * is invested. Anything else is its stored type; so is a paired leg: the pair counts as a transfer.
 */
val TransactionEntity.totalsType: TransactionType
    get() = when {
        transactionType != TransactionType.TRANSFER || isPairedTransferLeg -> transactionType
        countsAsSpending -> TransactionType.EXPENSE
        countsAsInvestment -> TransactionType.INVESTMENT
        else -> transactionType
    }

/**
 * This transaction as a total should see it: [TransactionEntity.amount] cut to
 * [countedAmount], or null when nothing of it counts, with its
 * [totalsType]. Only for computing totals — never display the result or move
 * a balance with it: its amount isn't what the user paid, nor its type what was stored.
 *
 * The cut copy drops its loan link, split shares and money back (the counted
 * part is none of them), which also makes this idempotent: callers that re-check rows
 * already passed through here don't subtract those parts twice. A retyped row is
 * no longer a transfer, so it isn't retyped again.
 */
fun TransactionEntity.forTotals(): TransactionEntity? {
    val counted = countedAmount()
    if (counted.signum() == 0) return null
    val row = if (totalsType != transactionType) copy(transactionType = totalsType) else this
    return if (counted.compareTo(amount) == 0) row else row.copy(
        amount = counted, loanId = null, loanContribution = null, lentSharesTotal = null,
        refundedTotal = null, refundLinkedTotal = null
    )
}

fun Iterable<TransactionEntity>.forTotals(): List<TransactionEntity> = mapNotNull { it.forTotals() }

/**
 * [forTotals] for a row with category splits: the splits shrink in proportion.
 * Each split's share is taken from rounded running totals, so no split can go
 * negative and they still sum exactly to the counted amount.
 */
@JvmName("forTotalsWithSplits")
fun TransactionWithSplits.forTotals(): TransactionWithSplits? {
    val counted = transaction.forTotals() ?: return null
    if (counted === transaction) return this
    if (splits.isEmpty() || counted.amount.compareTo(transaction.amount) == 0) return copy(transaction = counted)
    var running = BigDecimal.ZERO
    var assigned = BigDecimal.ZERO
    val scaled = splits.mapIndexed { i, split ->
        running += split.amount
        val upTo = if (i == splits.lastIndex) {
            counted.amount
        } else {
            running.multiply(counted.amount).divide(transaction.amount, MinorUnits.digits(transaction.currency), RoundingMode.HALF_EVEN)
        }
        val share = upTo - assigned
        assigned = upTo
        split.copy(amount = share)
    }
    return TransactionWithSplits(counted, scaled)
}

@JvmName("forTotalsWithSplitsList")
fun Iterable<TransactionWithSplits>.forTotals(): List<TransactionWithSplits> = mapNotNull { it.forTotals() }
