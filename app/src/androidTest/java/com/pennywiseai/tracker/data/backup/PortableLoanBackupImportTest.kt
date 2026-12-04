package com.pennywiseai.tracker.data.backup

import android.net.Uri
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.domain.loan.LoanMath
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.math.BigDecimal

@RunWith(AndroidJUnit4::class)
class PortableLoanBackupImportTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Room.inMemoryDatabaseBuilder(context, PennyWiseDatabase::class.java)
        .setDriver(AndroidSQLiteDriver()).build()
    private val importer = BackupImporter(
        context, db, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
        mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true)
    )
    private val backup = """
        {"_format":"PennyWise Backup v1.3","metadata":{"device":"iPhone"},"database":{
          "transactions":[
            {"id":1,"dateTime":"2026-07-01T10:00:00","transactionHash":"portable-bill","merchantName":"Test Bill",
             "amount":"10.005","currency":"JOD","category":"Food","transactionType":"EXPENSE",
             "bankName":"Test Bank","accountNumber":"1111"},
            {"id":2,"dateTime":"2026-07-02T10:00:00","transactionHash":"portable-payment","merchantName":"Test Payment",
             "amount":"8.505","currency":"JOD","category":"Others","transactionType":"INCOME",
             "loanId":1,"loanContribution":"3.005"}
          ],
          "loans":[{"id":1,"personName":"Test Person","direction":"LENT","originalAmount":"6.000",
                    "remainingAmount":"2.995","currency":"JOD","status":"ACTIVE",
                    "createdAt":"2026-07-01T10:00:00","updatedAt":"2026-07-02T10:00:00"}],
          "loan_shares":[{"id":1,"transactionId":1,"loanId":1,"amount":"2.005","createdAt":"2026-07-01T10:00:00"}]
        }}
    """.trimIndent()
    private val wire = backupJson.decodeFromString<PennyWiseBackup>(backup)
    private val sourcePayment = wire.database.transactions[1]
    private val androidBackup = backup.replace("\"device\":\"iPhone\"", "\"device\":\"Test Phone\"")

    @After
    fun close() = db.close()

    @Test
    fun mergeAttachesAnExactPartialRepaymentToANewLoanAndKeepsTheExistingTransaction() = runBlocking {
        val localId = saveLocalPayment(sourcePayment)
        val result = merge()
        assertEquals(1, result.importedTransactions)
        assertEquals(1, result.skippedDuplicates)
        val loan = db.loanDao().getAllLoans().first().single()
        val linked = requireNotNull(db.transactionDao().getTransactionById(localId))
        assertEquals("Test Local Note", linked.description)
        assertEquals(loan.id, linked.loanId)
        assertEquals(BigDecimal("3.005"), linked.loanContribution)
        val bill = requireNotNull(db.transactionDao().getTransactionByHash("portable-bill"))
        assertEquals(BigDecimal("2.005"), bill.lentSharesTotal)
        assertEquals(bill.id, db.loanDao().getSharesForLoan(loan.id).single().transactionId)
        assertEquals(loan.remainingAmount, LoanMath.remaining(
            loan.originalAmount, LoanMath.repaid(loan.direction, db.loanDao().getLinkedTransactions(loan.id))
        ))

        assertEquals(0, merge().importedTransactions)
        assertEquals(listOf(loan), db.loanDao().getAllLoans().first())
        assertEquals(1, db.loanDao().getSharesForLoan(loan.id).size)
    }

    @Test
    fun mergeKeepsAnEditedPaymentAndBothTransactionsWhenTheActiveLoanCannotBeRestored() = runBlocking {
        val edited = sourcePayment.copy(amount = BigDecimal("9.005"))
        val localId = saveLocalPayment(edited)
        val result = merge()
        assertEquals(1, result.importedTransactions)
        assertTrue(result.skippedRows >= 3)
        assertTrue(db.loanDao().getAllLoans().first().isEmpty())
        val local = requireNotNull(db.transactionDao().getTransactionById(localId))
        assertEquals(edited.amount, local.amount)
        assertEquals("Test Local Note", local.description)
        assertNull(local.loanId)
        assertNull(local.loanContribution)
        val bill = requireNotNull(db.transactionDao().getTransactionByHash("portable-bill"))
        assertNull(bill.lentSharesTotal)
        assertTrue(db.loanDao().getSharesForTransaction(bill.id).isEmpty())
    }

    @Test
    fun mergeLeavesABillThatInheritsAnotherProfileUntouchedEvenWhenTheHashMatches() = runBlocking {
        val sourceBill = wire.database.transactions[0]
        db.profileDao().insert(ProfileEntity(ProfileEntity.BUSINESS_ID, "Test Business", "#335577"))
        db.accountBalanceDao().insertBalance(AccountBalanceEntity(
            bankName = "Test Bank", accountLast4 = "1111", balance = BigDecimal("100.000"),
            timestamp = sourceBill.dateTime, currency = "JOD", profileId = ProfileEntity.BUSINESS_ID
        ))
        val localBillId = db.transactionDao().insertTransaction(sourceBill.copy(id = 0, profileId = null, description = "Test local bill"))
        val result = merge()
        assertEquals(1, result.importedTransactions)
        assertEquals(1, result.skippedRows)
        val loan = db.loanDao().getAllLoans().first().single()
        assertEquals(BigDecimal("2.995"), loan.remainingAmount)
        assertEquals(loan.id, requireNotNull(db.transactionDao().getTransactionByHash("portable-payment")).loanId)
        assertEquals("Test local bill", requireNotNull(db.transactionDao().getTransactionById(localBillId)).description)
        assertNull(requireNotNull(db.transactionDao().getTransactionById(localBillId)).lentSharesTotal)
        assertTrue(db.loanDao().getSharesForTransaction(localBillId).isEmpty())
    }

    @Test
    fun mergeSkipsEveryPortableLoanWithAnAmbiguousIdAndLeavesTransactionsUnlinked() = runBlocking {
        val loan = wire.database.loans.single()
        val duplicate = wire.copy(database = wire.database.copy(loans = listOf(loan, loan.copy(personName = "Other Test Person"))))
        val result = merge(backupJson.encodeToString(duplicate))
        assertEquals(2, result.importedTransactions)
        assertTrue(result.skippedRows >= 2)
        assertTrue(db.loanDao().getAllLoans().first().isEmpty())
        for (row in db.transactionDao().getAllTransactions().first()) {
            assertNull(row.loanId)
            assertNull(row.lentSharesTotal)
        }
    }

    @Test
    fun mergeOfAnAndroidBackupStillLinksRepaymentsAndSharesWhileInserting() = runBlocking {
        val result = merge(androidBackup)
        assertEquals(2, result.importedTransactions)
        assertEquals(0, result.skippedRows)
        val loan = db.loanDao().getAllLoans().first().single()
        assertEquals(BigDecimal("2.995"), loan.remainingAmount)
        val payment = requireNotNull(db.transactionDao().getTransactionByHash("portable-payment"))
        assertEquals(loan.id, payment.loanId)
        assertEquals(BigDecimal("3.005"), payment.loanContribution)
        val bill = requireNotNull(db.transactionDao().getTransactionByHash("portable-bill"))
        assertEquals(BigDecimal("2.005"), bill.lentSharesTotal)
    }

    @Test
    fun mergeOfAnAndroidBackupKeepsItsLoanAndTheLocalPaymentAsBefore() = runBlocking {
        val edited = sourcePayment.copy(amount = BigDecimal("9.005"))
        val localId = saveLocalPayment(edited)
        val result = merge(androidBackup)
        assertEquals(1, result.importedTransactions)
        assertEquals(0, result.skippedRows)
        val loan = db.loanDao().getAllLoans().first().single()
        assertEquals(BigDecimal("2.995"), loan.remainingAmount)
        val local = requireNotNull(db.transactionDao().getTransactionById(localId))
        assertEquals(edited.amount, local.amount)
        assertNull(local.loanId)
        val bill = requireNotNull(db.transactionDao().getTransactionByHash("portable-bill"))
        assertEquals(BigDecimal("2.005"), bill.lentSharesTotal)
    }

    private suspend fun saveLocalPayment(payment: TransactionEntity): Long =
        db.transactionDao().insertTransaction(payment.copy(id = 0, loanId = null, loanContribution = null, description = "Test Local Note"))

    private suspend fun merge(archive: String = backup): ImportResult.Success {
        val file = File.createTempFile("portable-loan-", ".json", context.cacheDir)
        try {
            file.writeText(archive)
            val result = importer.importBackup(Uri.fromFile(file), ImportStrategy.MERGE)
            assertTrue("$result", result is ImportResult.Success)
            return result as ImportResult.Success
        } finally {
            file.delete()
        }
    }
}
