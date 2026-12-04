package com.pennywiseai.shared.data.backup

import com.pennywiseai.shared.domain.loans.Loans
import com.pennywiseai.shared.domain.money.BillShareRules
import com.pennywiseai.shared.domain.money.LinkedMovements
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class AndroidExportLoanRepayment(val loanId: Long, val amountMinor: Long)

/** Android derives an active loan's balance from the payment portions on its live transactions. */
internal class SharedAndroidLoanExport(
    private val snapshot: SharedBackupSnapshot,
    private val zone: TimeZone,
    private val transactionIds: Set<Long>,
    private val omit: (String, Int) -> Unit
) {
    private data class Loan(
        val id: Long,
        val row: SharedBackupLoan,
        val currency: String,
        val remaining: Long,
        val createdAt: String
    )

    private data class Repayment(
        val transactionId: Long,
        val source: SharedBackupTransaction,
        val value: AndroidExportLoanRepayment,
        val payments: List<SharedBackupLoanPayment>
    )

    private data class LoanPlan(val loan: Loan, val links: List<Repayment>, val supportsShares: Boolean)

    private val goalSources = snapshot.goals.orEmpty().asSequence().filter { it.dueEpochMillis != null }
        .flatMap { it.contributions.asSequence() }.mapNotNull { it.sourceTransactionIndex }.toSet()
    private val plans = planLoans()
    val repayments = plans.flatMap { it.links }.associate { it.transactionId to it.value }
    val loans = plans.map { encodeLoan(it.loan) }
    val shares = encodeShares()

    private fun planLoans(): List<LoanPlan> {
        val loans = validLoans()
        // Android has one loanId/loanContribution pair per ledger transaction. Preserve
        // the portion only where all competing links belong to the same loan.
        val candidates = loans.flatMap { loan ->
            val links = eligibleRepayments(loan)
            links.takeIf { it.sumOf { link -> link.payments.size } == loan.row.payments.size }.orEmpty()
        }
        val links = candidates.groupBy { it.transactionId }.values.mapNotNull { it.singleOrNull() }
            .groupBy { it.value.loanId }
        return loans.mapNotNull { loan ->
            val linked = links[loan.id].orEmpty()
            val originalCount = loan.row.payments.size
            val complete = linked.sumOf { it.payments.size } == originalCount
            if (!complete) {
                omit("individual loan repayment records", originalCount)
                if (loan.remaining > 0) {
                    omit("active loans with unsupported repayments", 1)
                    return@mapNotNull null
                }
            } else {
                omit("individual loan repayment records", originalCount - linked.size)
                omit("loan repayment dates or notes", linked.count { repayment ->
                    repayment.payments.any {
                        it.occurredAtEpochMillis != repayment.source.occurredAtEpochMillis ||
                            (it.note != null && it.note != repayment.source.note)
                    }
                })
            }
            if (loan.row.isArchived) omit("archived loan status", 1)
            // A partially evidenced settled loan would turn the unseen difference into
            // settlement loss on Android if either a repayment or a bill gave it a source.
            LoanPlan(loan, linked.takeIf { complete }.orEmpty(), supportsShares = complete)
        }
    }

    private fun validLoans(): List<Loan> {
        val loans = snapshot.loans.orEmpty().mapIndexedNotNull { index, row ->
            val currency = row.currency.trim().uppercase()
            val amounts = row.payments.map { it.amountMinor }
            if (row.uid.isBlank() || !currency.matches(CURRENCY) ||
                Loans.loanProblem(row.personName, row.direction, row.amountMinor, currency) != null ||
                !BillShareRules.fitsPrincipal(row.amountMinor, amounts)
            ) {
                omit("invalid loans", 1)
                omit("individual loan repayment records", amounts.size)
                return@mapIndexedNotNull null
            }
            val remaining = amounts.fold(row.amountMinor) { balance, amount -> balance - amount }
            Loan(index.toLong() + 1, row, currency, remaining, androidLocalMoment(row.createdAtEpochMillis, zone))
        }
        val uids = loans.groupingBy { it.row.uid }.eachCount()
        val identities = loans.groupingBy { it.mergeIdentity() }.eachCount()
        return loans.filter { loan ->
            val unique = uids[loan.row.uid] == 1 && identities[loan.mergeIdentity()] == 1
            if (!unique) {
                omit("loans with ambiguous Android identities", 1)
                omit("individual loan repayment records", loan.row.payments.size)
            }
            unique
        }
    }

    // LoanEntity has no portable UID. Android MERGE matches these three fields, without currency.
    private fun Loan.mergeIdentity() = Triple(row.personName, row.direction, createdAt)

    private fun eligibleRepayments(loan: Loan): List<Repayment> {
        val kind = LinkedMovements.loanRepaymentKind(loan.row.direction)
        return loan.row.payments.groupBy { it.sourceTransactionIndex }.mapNotNull { (index, payments) ->
            val position = index ?: return@mapNotNull null
            val source = sourceAt(position) ?: return@mapNotNull null
            val amounts = payments.map { it.amountMinor }
            if (position in goalSources || source.splits.isNotEmpty() || source.reimbursementStatus != null ||
                !LinkedMovements.eligible(kind, source.transactionType.uppercase(), source.isRefund, source.currency, loan.currency) ||
                !BillShareRules.fitsPrincipal(source.amountMinor, amounts)
            ) return@mapNotNull null
            val transactionId = position.toLong() + 1
            Repayment(transactionId, source, AndroidExportLoanRepayment(loan.id, amounts.sum()), payments)
        }
    }

    private fun encodeLoan(loan: Loan): JsonObject = buildJsonObject {
        val row = loan.row
        put("id", loan.id)
        put("personName", row.personName)
        put("direction", row.direction)
        put("originalAmount", androidPlainMinor(row.amountMinor, loan.currency))
        put("remainingAmount", androidPlainMinor(loan.remaining, loan.currency))
        put("currency", loan.currency)
        put("status", if (loan.remaining == 0L) "SETTLED" else "ACTIVE")
        row.note?.let { put("note", it) }
        if (loan.remaining == 0L) {
            row.payments.maxOfOrNull { it.occurredAtEpochMillis }
                ?.let { put("settledAt", androidLocalMoment(it, zone)) }
        }
        put("createdAt", loan.createdAt)
        put("updatedAt", loan.createdAt)
    }

    private fun encodeShares(): List<JsonObject> {
        val byUid = plans.filter { it.supportsShares && it.loan.row.direction == Loans.LENT }.associate { it.loan.row.uid to it.loan }
        val availableByLoan = byUid.values.associate { it.id to it.row.amountMinor }.toMutableMap()
        val availableBySource = mutableMapOf<Long, Long>()
        val peopleBySource = mutableMapOf<Long, Int>()
        val rows = snapshot.extras?.billShares.orEmpty()
        val uids = rows.groupingBy { it.uid }.eachCount()
        val people = rows.groupingBy { it.sourceTransactionIndex to byUid[it.loanUid]?.person() }.eachCount()
        val exported = buildList {
            rows.forEachIndexed { index, share ->
                val position = share.sourceTransactionIndex ?: return@forEachIndexed
                val transactionId = position.toLong() + 1
                val source = sourceAt(position) ?: return@forEachIndexed
                val loan = byUid[share.loanUid] ?: return@forEachIndexed
                if (transactionId in repayments || source.isRefund || !loan.currency.equals(source.currency, true) ||
                    !loan.currency.equals(share.currency, true) || share.uid.isBlank() || uids[share.uid] != 1 ||
                    people[position to loan.person()] != 1 ||
                    BillShareRules.sourceProblem(source.transactionType.uppercase(), source.splits.isNotEmpty(), source.amountMinor) != null
                ) return@forEachIndexed
                val available = availableBySource[transactionId] ?: source.amountMinor
                val principal = availableByLoan.getValue(loan.id)
                val recipients = peopleBySource[transactionId] ?: 0
                if (BillShareRules.shareProblem(share.amountMinor, minOf(available, principal), false, recipients) != null) {
                    return@forEachIndexed
                }
                availableBySource[transactionId] = available - share.amountMinor
                availableByLoan[loan.id] = principal - share.amountMinor
                peopleBySource[transactionId] = recipients + 1
                add(buildJsonObject {
                    put("id", index.toLong() + 1)
                    put("transactionId", transactionId)
                    put("loanId", loan.id)
                    put("amount", androidPlainMinor(share.amountMinor, loan.currency))
                    put("createdAt", androidLocalMoment(share.occurredAtEpochMillis, zone))
                })
            }
        }
        omit("bill shares", rows.size - exported.size)
        return exported
    }

    private fun Loan.person(): String = row.personName.trim().lowercase()

    private fun sourceAt(position: Int): SharedBackupTransaction? =
        snapshot.transactions.getOrNull(position)?.takeIf { position.toLong() + 1 in transactionIds }

    private companion object {
        val CURRENCY = Regex("[A-Z]{3}")
    }
}
