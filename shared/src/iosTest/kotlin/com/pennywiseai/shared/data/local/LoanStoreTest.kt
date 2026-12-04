package com.pennywiseai.shared.data.local

import androidx.room3.Room
import androidx.room3.useReaderConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.pennywiseai.shared.data.backup.SharedBackupLoanPayment
import com.pennywiseai.shared.data.backup.SharedBackupTables
import com.pennywiseai.shared.data.backup.toSnapshot
import com.pennywiseai.shared.data.backup.toTables
import com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity
import com.pennywiseai.shared.data.local.entity.SharedLoanEntity
import com.pennywiseai.shared.data.local.entity.SharedLoanPaymentEntity
import com.pennywiseai.shared.domain.loans.InvalidLoanException
import com.pennywiseai.shared.domain.loans.Loans
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Loans on a real Room database (iOS only: the Android target has no shared database). Synthetic values. */
class LoanStoreTest {
    private val db = Room.inMemoryDatabaseBuilder<SharedDatabase>()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.Default)
        .build()
    private val loans = db.loanDao()

    @AfterTest
    fun close() = db.close()

    private suspend fun newLoan(uid: String = "loan-1", amountMinor: Long = 50_000, currency: String = "JOD", direction: String = Loans.LENT) =
        loans.create(
            SharedLoanEntity(
                uid = uid, personName = "Test Person", direction = direction, amountMinor = amountMinor, currency = currency,
                occurredAtEpochMillis = 1L, createdAtEpochMillis = 1L, updatedAtEpochMillis = 1L
            )
        )

    private suspend fun pay(loanId: Long, amountMinor: Long, uid: String, currency: String = "JOD") = loans.addPayment(
        SharedLoanPaymentEntity(uid = uid, loanId = loanId, amountMinor = amountMinor, occurredAtEpochMillis = 1_000L, createdAtEpochMillis = 1L),
        currency
    )

    private suspend fun left(loanId: Long): Long? {
        val loan = loans.loan(loanId) ?: return null
        return Loans.remainingMinor(loan.amountMinor, loans.payments(loanId).map { it.amountMinor })
    }

    @Test
    fun lendFiftyGetTwentyBackLeavesThirtyAndARepeatedSaveAddsNothing() = runTest {
        val id = newLoan()
        assertEquals(id, newLoan()) // the same form saved twice

        pay(id, 20_000, "p-1")
        pay(id, 20_000, "p-1") // a retried save

        assertEquals(1, loans.loans().size)
        assertEquals(1, loans.payments(id).size)
        assertEquals(30_000L, left(id))
    }

    @Test
    fun aPaymentCantTakeALoanBelowZeroAndTheLastOneSettlesIt() = runTest {
        val id = newLoan(amountMinor = 10_005) // 10.005 JOD
        pay(id, 3_001, "p-1")
        assertFailsWith<InvalidLoanException> { pay(id, 7_005, "p-2") }
        assertEquals(1, loans.payments(id).size)
        pay(id, 7_004, "p-3")
        assertEquals(0L, left(id))
        // Settled: nothing more can be paid.
        assertFailsWith<InvalidLoanException> { pay(id, 1, "p-4") }
        assertFailsWith<InvalidLoanException> { pay(id, 0, "p-5") }
        // Lowering the amount below what was paid is refused the same way.
        assertFailsWith<InvalidLoanException> {
            loans.update(id, "Test Person", Loans.LENT, 10_004, "JOD", null, 1L, 2L)
        }
        assertEquals(10_005L, loans.loan(id)?.amountMinor)
        // Removing a payment makes it owed again.
        loans.deletePayment(loans.payments(id).single { it.uid == "p-3" }.id)
        assertEquals(7_004L, left(id))
    }

    @Test
    fun usdIsNeverPaidOnAJodLoan() = runTest {
        val id = newLoan()
        val refused = assertFailsWith<InvalidLoanException> { pay(id, 10_000, "p-1", currency = "USD") }
        assertEquals("This loan is in JOD. Record the payment in JOD, not USD.", refused.message)
        assertTrue(loans.payments(id).isEmpty())
    }

    @Test
    fun aLoansCurrencyIsFixedOncePaymentsWereMade() = runTest {
        val id = newLoan()
        loans.update(id, "Test Friend", Loans.BORROWED, 30_000, "usd", "Test note", 500L, 2L)
        val edited = loans.loan(id)
        assertEquals("USD", edited?.currency)
        assertEquals(Loans.BORROWED, edited?.direction)
        assertEquals("Test Friend", edited?.personName)

        pay(id, 1_000, "p-1", currency = "USD")
        assertFailsWith<InvalidLoanException> { loans.update(id, "Test Friend", Loans.BORROWED, 30_000, "JOD", null, 500L, 3L) }
        assertEquals("USD", loans.loan(id)?.currency)
    }

    @Test
    fun deletingALoanDeletesItsPaymentsAndASecondDeleteChangesNothing() = runTest {
        val id = newLoan()
        pay(id, 1_000, "p-1")
        loans.delete(id)
        loans.delete(id)
        assertNull(loans.loan(id))
        assertTrue(loans.allPayments().isEmpty())
        assertFailsWith<InvalidLoanException> { pay(id, 1_000, "p-2") }
    }

    @Test
    fun paymentsAreNotTransactionsAndMoveNoBalance() = runTest {
        db.ledgerDao().saveAccount(
            SharedAccountBalanceEntity(
                bankName = "Test Wallet", accountLast4 = "0001", timestampEpochMillis = 1L, balanceMinor = 100_000,
                accountType = "SAVINGS", isCreditCard = false, currency = "JOD", createdAtEpochMillis = 1L
            )
        )
        val lent = newLoan(uid = "loan-1")
        val borrowed = newLoan(uid = "loan-2", direction = Loans.BORROWED)
        pay(lent, 20_000, "p-1")
        pay(borrowed, 5_000, "p-2")

        // Spending and income read transactions only (PeriodSpending), and there are none:
        // getting 20 back is not income, and paying 5 back is not spending.
        assertTrue(db.backupDao().read().transactions.isEmpty())
        assertEquals(100_000L, db.accountBalanceDao().getLatest("Test Wallet", "0001")?.balanceMinor)
    }

    @Test
    fun theMigrationBuildsTheSameTablesRoomDoes() = runTest {
        // Compare SQLite's schema metadata after the original creation and later migrations.
        // The raw CREATE strings differ when SQLite adds a column with ALTER TABLE.
        val queries = listOf("shared_loans", "shared_loan_payments", "shared_bill_shares").map { table ->
            """
            SELECT 'column:' || name || ':' || type || ':' || "notnull" || ':' || COALESCE(dflt_value, '') || ':' || pk
              FROM pragma_table_info('$table')
            UNION ALL
            SELECT 'foreign key:' || "table" || ':' || "from" || ':' || "to" || ':' || on_update || ':' || on_delete
              FROM pragma_foreign_key_list('$table')
            UNION ALL
            SELECT 'index:' || i.name || ':' || i."unique" || ':' || ix.seqno || ':' || ix.name
              FROM pragma_index_list('$table') i JOIN pragma_index_info(i.name) ix
            ORDER BY 1
            """.trimIndent()
        }
        val stored = db.useReaderConnection { connection ->
            queries.map { sql ->
                connection.usePrepared(sql) { statement ->
                    buildList { while (statement.step()) add(statement.getText(0)) }
                }
            }
        }
        val migrated = BundledSQLiteDriver().open(":memory:").use { connection ->
            connection.execSQL("CREATE TABLE shared_transactions(id INTEGER PRIMARY KEY)")
            connection.execSQL("CREATE TABLE shared_goal_contributions(id INTEGER PRIMARY KEY)")
            connection.execSQL("CREATE TABLE shared_cards(id INTEGER PRIMARY KEY)")
            SharedDatabase.MIGRATION_7_8.migrate(connection)
            SharedDatabase.MIGRATION_12_13.migrate(connection)
            SharedDatabase.MIGRATION_14_15.migrate(connection)
            queries.map { sql ->
                connection.prepare(sql).use { statement ->
                    buildList { while (statement.step()) add(statement.getText(0)) }
                }
            }
        }
        assertEquals(migrated, stored)
    }

    @Test
    fun loansRoundTripThroughABackupWithTheirUidsAndThreeDecimals() = runTest {
        val id = newLoan(amountMinor = 10_005, direction = Loans.BORROWED)
        pay(id, 3_001, "p-1")
        val exported = db.backupDao().read().toSnapshot()

        loans.delete(id)
        newLoan(uid = "loan-other")
        db.backupDao().replace(exported.toTables(nowEpochMillis = 5L))

        val restored = loans.loans().single()
        assertEquals("loan-1", restored.uid)
        assertEquals(Loans.BORROWED, restored.direction)
        assertEquals(listOf("p-1"), loans.payments(restored.id).map { it.uid })
        assertEquals(7_004L, left(restored.id))
        // Restoring the same file again leaves one copy.
        db.backupDao().replace(exported.toTables(nowEpochMillis = 6L))
        assertEquals(1, loans.loans().size)
        assertEquals(1, loans.allPayments().size)
    }

    @Test
    fun aBackupMadeBeforeLoansLeavesTheLoansHere() = runTest {
        newLoan()
        db.backupDao().replace(SharedBackupTables(emptyList(), emptyList(), emptyList(), emptyList()))
        assertEquals(1, loans.loans().size)
    }

    @Test
    fun aBackupLoanPaidPastItsAmountRefusesTheWholeRestore() = runTest {
        newLoan()
        val damaged = db.backupDao().read().toSnapshot().let { snapshot ->
            snapshot.copy(loans = snapshot.loans!!.map { it.copy(payments = listOf(SharedBackupLoanPayment("p-1", 50_001, 0L, null))) })
        }
        assertFailsWith<InvalidLoanException> { db.backupDao().replace(damaged.toTables(5L)) }
        assertEquals(1, loans.loans().size)
        assertTrue(loans.allPayments().isEmpty())
    }
}
