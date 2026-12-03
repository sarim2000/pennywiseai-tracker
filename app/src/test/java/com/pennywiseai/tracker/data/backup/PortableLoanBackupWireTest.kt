package com.pennywiseai.tracker.data.backup

import com.pennywiseai.shared.data.backup.SharedAndroidBackupReader
import com.pennywiseai.shared.data.backup.SharedAndroidBackupWriter
import com.pennywiseai.shared.data.backup.SharedBackupBillShare
import com.pennywiseai.shared.data.backup.SharedBackupExport
import com.pennywiseai.shared.data.backup.SharedBackupExtras
import com.pennywiseai.shared.data.backup.SharedBackupLoan
import com.pennywiseai.shared.data.backup.SharedBackupLoanPayment
import com.pennywiseai.shared.data.backup.SharedBackupSnapshot
import com.pennywiseai.shared.data.backup.SharedBackupTransaction
import com.pennywiseai.tracker.data.database.entity.LoanDirection
import com.pennywiseai.tracker.data.database.entity.LoanStatus
import com.pennywiseai.tracker.domain.loan.LoanMath
import kotlinx.serialization.decodeFromString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

/** Decodes the output of the iPhone writer using the actual Android backup entity serializers. */
class PortableLoanBackupWireTest {
    private val at = 1_782_864_000_000L
    private val source = "12345678-1234-1234-1234-123456789abc"

    @Test
    fun androidWireKeepsSharesAndPooledPortionsAtTheCorrectTransactions() {
        val archive = archive(payments = listOf(payment("first", 1_005, 1), payment("second", 2_000, 1)))
        val json = requireNotNull(archive.json)
        val android = backupJson.decodeFromString<PennyWiseBackup>(json)
        val (bill, repayment) = android.database.transactions
        val loan = android.database.loans.single()
        val share = android.database.loanShares.single()

        assertEquals("iPhone", android.metadata.device)
        assertEquals(1, android.metadata.statistics.totalLoanShares)
        assertEquals("portable-bill", bill.transactionHash)
        assertEquals("ios:$source:97", repayment.transactionHash)
        assertEquals(bill.id, share.transactionId)
        assertEquals(loan.id, share.loanId)
        assertEquals(BigDecimal("2.005"), share.amount)
        assertNull(bill.lentSharesTotal)
        assertNull(bill.loanId)
        assertEquals(loan.id, repayment.loanId)
        assertEquals(BigDecimal("3.005"), repayment.loanContribution)
        assertEquals(LoanDirection.LENT, loan.direction)
        assertEquals("JOD", loan.currency)
        assertEquals(BigDecimal("6.000"), loan.originalAmount)
        assertEquals(BigDecimal("2.995"), loan.remainingAmount)
        assertEquals(loan.remainingAmount, LoanMath.remaining(loan.originalAmount, LoanMath.repaid(loan.direction, listOf(repayment))))

        val back = requireNotNull(SharedAndroidBackupReader.parse(json, "UTC").snapshot)
        val importedShare = requireNotNull(back.extras?.billShares).single()
        assertEquals(0, importedShare.sourceTransactionIndex)
        assertEquals(2_005L, importedShare.amountMinor)
        val importedLoan = requireNotNull(back.loans).single()
        assertEquals(importedLoan.uid, importedShare.loanUid)
        assertEquals(6_000L, importedLoan.amountMinor)
        assertEquals(3_005L, importedLoan.payments.single().amountMinor)
        assertEquals(1, importedLoan.payments.single().sourceTransactionIndex)
    }

    @Test
    fun activeLoansWithUnlinkedRepaymentsAreExplicitlyOmitted() {
        val output = archive(payments = listOf(payment("linked", 1_005, 1), payment("unlinked", 2_000, null)))
        val android = backupJson.decodeFromString<PennyWiseBackup>(requireNotNull(output.json))
        assertTrue(android.database.loans.isEmpty())
        assertTrue(android.database.loanShares.isEmpty())
        assertEquals(listOf(null, null), android.database.transactions.map { it.loanId })
        assertEquals(1, output.omittedSections["active loans with unsupported repayments"])
        assertEquals(1, output.omittedSections["bill shares"])
    }

    @Test
    fun settledLoansWithIncompleteEvidenceKeepZeroWithoutClaimingPartialRepaymentsOrShares() {
        val output = archive(payments = listOf(payment("linked", 1_005, 1), payment("unlinked", 4_995, null)))
        val android = backupJson.decodeFromString<PennyWiseBackup>(requireNotNull(output.json))
        val loan = android.database.loans.single()
        assertEquals(LoanStatus.SETTLED, loan.status)
        assertEquals(0, loan.remainingAmount.signum())
        assertEquals(BigDecimal("6.000"), loan.originalAmount)
        assertTrue(android.database.loanShares.isEmpty())
        assertEquals(listOf(null, null), android.database.transactions.map { it.loanId })
        assertEquals(1, output.omittedSections["bill shares"])
    }

    private fun payment(uid: String, amount: Long, position: Int?) =
        SharedBackupLoanPayment(uid, amount, at + 1_000, null, position)

    private fun archive(payments: List<SharedBackupLoanPayment>) = SharedAndroidBackupWriter.encode(
        SharedBackupExport(
            SharedBackupSnapshot(
                categories = emptyList(), accounts = emptyList(), budgets = emptyList(),
                transactions = listOf(
                    transaction("Test Bill", "EXPENSE", 10_005, "portable-bill"),
                    transaction("Test Repayment", "INCOME", 8_505, null)
                ),
                loans = listOf(SharedBackupLoan("fixture-loan", "Test Person", "LENT", 6_000, "JOD", null, at, at, payments)),
                extras = SharedBackupExtras(billShares = listOf(
                    SharedBackupBillShare("fixture-share", "fixture-loan", 2_005, "JOD", at, 0)
                ))
            ),
            transactionIds = listOf(83L, 97L)
        ),
        source, "UTC", at + 2_000
    )

    private fun transaction(merchant: String, type: String, minor: Long, hash: String?) = SharedBackupTransaction(
        merchantName = merchant, category = "Test Category", amountMinor = minor, currency = "JOD",
        transactionType = type, occurredAtEpochMillis = at, note = null, bankName = null, accountLast4 = null,
        transactionHash = hash, reference = null, balanceAfterMinor = null
    )
}
