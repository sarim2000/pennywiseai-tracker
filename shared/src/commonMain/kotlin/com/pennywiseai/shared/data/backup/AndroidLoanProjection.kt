package com.pennywiseai.shared.data.backup

import com.pennywiseai.shared.domain.loans.Loans
import com.pennywiseai.shared.domain.money.BillShareRules
import com.pennywiseai.shared.domain.money.LinkedMovements

internal data class AndroidLoanRow(
    val loan: SharedBackupLoan,
    val paidMinor: Long,
    val settledAtEpochMillis: Long?
)

internal data class AndroidLoanPosting(
    val loanId: Long,
    val source: IndexedValue<SharedBackupTransaction>,
    val contributionMinor: Long
)

internal data class AndroidBillShareRow(
    val id: Long?,
    val loanId: Long,
    val source: IndexedValue<SharedBackupTransaction>,
    val amountMinor: Long,
    val createdAtEpochMillis: Long
)

/** Android records the aggregate debt on the loan and the individual evidence on ledger links. */
internal class AndroidLoanProjection(
    loanRows: Map<Long, AndroidLoanRow>,
    postings: List<AndroidLoanPosting>,
    shareRows: List<AndroidBillShareRow>
) {
    var omittedDetails = 0
        private set
    var skippedShares = 0
        private set

    val loans = buildLoans(loanRows, postings)
    val shares = buildShares(loanRows, shareRows)

    private fun buildLoans(loans: Map<Long, AndroidLoanRow>, postings: List<AndroidLoanPosting>): List<SharedBackupLoan> {
        val byLoan = postings.groupBy { it.loanId }
        return loans.map { (loanId, row) ->
            val loan = row.loan
            val kind = LinkedMovements.loanRepaymentKind(loan.direction)
            val linked = byLoan[loanId].orEmpty().mapNotNull { posting ->
                val (position, source) = posting.source
                val amount = posting.contributionMinor
                if (amount !in 1..source.amountMinor ||
                    !LinkedMovements.eligible(kind, source.transactionType, source.isRefund, source.currency, loan.currency)
                ) {
                    omittedDetails++
                    null
                } else {
                    SharedBackupLoanPayment(
                        uid = "${loan.uid}:payment:${source.transactionHash}",
                        amountMinor = amount,
                        occurredAtEpochMillis = source.occurredAtEpochMillis,
                        note = source.note,
                        sourceTransactionIndex = position
                    )
                }
            }
            // A conflicting set of links cannot say which payment part contributed to the stored balance.
            val established = if (BillShareRules.fitsPrincipal(row.paidMinor, linked.map { it.amountMinor })) {
                linked
            } else {
                omittedDetails += linked.size
                emptyList()
            }
            val residual = established.fold(row.paidMinor) { remaining, payment -> remaining - payment.amountMinor }
            val payments = if (residual == 0L) established else {
                omittedDetails++
                established + SharedBackupLoanPayment(
                    uid = "${loan.uid}:paid",
                    amountMinor = residual,
                    occurredAtEpochMillis = row.settledAtEpochMillis ?: loan.occurredAtEpochMillis,
                    note = "Balance brought forward from Android"
                )
            }
            loan.copy(payments = payments)
        }
    }

    private fun buildShares(loans: Map<Long, AndroidLoanRow>, rows: List<AndroidBillShareRow>): List<SharedBackupBillShare> {
        val recipients = rows.groupingBy { row -> row.source.index to recipient(loans.getValue(row.loanId).loan) }.eachCount()
        val remainingByLoan = mutableMapOf<Long, Long>()
        val remainingByBill = mutableMapOf<Int, Long>()
        val peopleByBill = mutableMapOf<Int, Int>()
        return rows.mapNotNull { row ->
            val loan = loans.getValue(row.loanId).loan
            val (position, bill) = row.source
            val billAvailable = remainingByBill[position] ?: bill.amountMinor
            val loanAvailable = remainingByLoan[row.loanId] ?: loan.amountMinor
            val people = peopleByBill[position] ?: 0
            val duplicate = recipients[position to recipient(loan)] != 1
            if (duplicate || loan.direction != Loans.LENT || loan.currency != bill.currency || bill.isRefund ||
                BillShareRules.sourceProblem(bill.transactionType, bill.splits.isNotEmpty(), bill.amountMinor) != null ||
                BillShareRules.shareProblem(row.amountMinor, minOf(billAvailable, loanAvailable), false, people) != null
            ) {
                skippedShares++
                null
            } else {
                remainingByBill[position] = billAvailable - row.amountMinor
                remainingByLoan[row.loanId] = loanAvailable - row.amountMinor
                peopleByBill[position] = people + 1
                val identity = row.id?.let { "id:$it" } ?: "bill:${bill.transactionHash}"
                SharedBackupBillShare(
                    uid = "${loan.uid}:share:$identity",
                    loanUid = loan.uid,
                    amountMinor = row.amountMinor,
                    currency = loan.currency,
                    occurredAtEpochMillis = row.createdAtEpochMillis,
                    sourceTransactionIndex = position
                )
            }
        }
    }

    private fun recipient(loan: SharedBackupLoan): String = loan.personName.trim().lowercase()
}
