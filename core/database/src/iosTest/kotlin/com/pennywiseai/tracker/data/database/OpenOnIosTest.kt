package com.pennywiseai.tracker.data.database

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.core.dates.localDateOf
import com.pennywiseai.core.dates.localDateTimeOf
import com.pennywiseai.core.decimal.decimalOf
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import kotlinx.coroutines.test.runTest
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import kotlin.test.Test
import kotlin.test.assertEquals

/** The whole database links, opens a new file and keeps what it is given on iOS. */
class OpenOnIosTest {
    private val path = NSTemporaryDirectory() + NSUUID().UUIDString + ".db"

    private fun open() = Room.databaseBuilder(path) { PennyWiseDatabaseConstructor.initialize() }
        .withPennyWiseSetup()
        .setDriver(BundledSQLiteDriver())
        .build()

    @Test
    fun aNewFileIsSeededAndKeepsARowAcrossOpens() = runTest {
        val at = localDateTimeOf(localDateOf(2026, 1, 15), 12, 0)
        val first = open()
        assertEquals(DefaultCategoryData.ALL.map { it.name }.toSet(), first.categoryDao().getAllCategoriesList().map { it.name }.toSet())
        assertEquals(listOf(1L, 2L), first.profileDao().getAllProfiles().map { it.id }.sorted())
        first.transactionDao().insertTransaction(
            TransactionEntity(
                id = 1, amount = decimalOf(25050, 2), merchantName = "Synthetic Shop", category = "Others",
                transactionType = TransactionType.EXPENSE, dateTime = at, transactionHash = "ios-1", createdAt = at, updatedAt = at,
            )
        )
        first.close()

        val second = open()
        val row = second.transactionDao().getTransactionById(1)!!
        assertEquals("250.50", row.amount.toPlainString())
        assertEquals(at, row.dateTime)
        second.close()
    }
}
