package com.pennywiseai.shared.data.backup

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.shared.data.local.SharedDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AndroidLoanProjectionStoreTest {
    private val database = Room.inMemoryDatabaseBuilder<SharedDatabase>()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.Default)
        .build()

    @AfterTest
    fun close() = database.close()

    @Test
    fun selectedAndroidEvidenceSurvivesMergeAndNativeReplacementAsSeparateLinks() = runTest {
        val converter = SharedAndroidBackupReader.parse(ANDROID_LOAN_FIXTURE, "Asia/Amman")
        val android = assertNotNull(converter.snapshot).toTables(1)
        val backup = database.backupDao()
        val result = backup.mergeAndroid(android)
        assertEquals(2, result.loans)
        assertEquals(2, result.billShares)
        assertEquals(0, result.unlinkedMovements)
        val repeated = backup.mergeAndroid(android)
        assertEquals(0, repeated.billShares)
        assertEquals(0, repeated.loans)

        val exported = backup.read().toSnapshot()
        checkLinks(exported)
        backup.replace(exported.toTables(2))
        checkLinks(backup.read().toSnapshot())
    }

    private fun checkLinks(snapshot: SharedBackupSnapshot) {
        val loans = assertNotNull(snapshot.loans).associateBy { it.direction }
        val lent = loans.getValue("LENT")
        val borrowed = loans.getValue("BORROWED")
        val shares = assertNotNull(snapshot.extras?.billShares)
        assertEquals(2, shares.size)
        assertEquals(setOf(lent.uid), shares.map { it.loanUid }.toSet())
        assertEquals(
            mapOf("fixture-lunch" to 4_005L, "fixture-dinner" to 3_000L),
            shares.associate { assertNotNull(snapshot.transactions[assertNotNull(it.sourceTransactionIndex)].transactionHash) to it.amountMinor }
        )
        assertEquals(
            mapOf("fixture-repayment-partial" to 2_500L, "fixture-repayment-whole" to 1_005L),
            lent.payments.mapNotNull { payment ->
                payment.sourceTransactionIndex?.let { assertNotNull(snapshot.transactions[it].transactionHash) to payment.amountMinor }
            }.toMap()
        )
        val residual = lent.payments.single { it.uid == "${lent.uid}:paid" }
        assertNull(residual.sourceTransactionIndex)
        assertEquals(1_840L, residual.amountMinor)
        assertEquals(7_000L, lent.amountMinor - lent.payments.sumOf { it.amountMinor })
        val returned = borrowed.payments.single()
        assertEquals("fixture-borrowed-repayment", snapshot.transactions[assertNotNull(returned.sourceTransactionIndex)].transactionHash)
        assertEquals(1_200L, returned.amountMinor)
    }
}
