package com.pennywiseai.tracker.data.database

import androidx.room3.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.math.BigDecimal
import java.time.LocalDateTime

/** The real SQL behind "derived" vs anchor rows in the #982 shift. */
@RunWith(AndroidJUnit4::class)
class BalanceRowsAfterTest {
    private val db = Room.inMemoryDatabaseBuilder(
        InstrumentationRegistry.getInstrumentation().targetContext, PennyWiseDatabase::class.java
    ).build()

    @After fun close() = db.close()

    private fun at(h: Int) = LocalDateTime.of(2026, 1, 1, h, 0)

    @Test fun marksDerivedRowsAndAnchors() = runBlocking {
        fun txn(id: Long, balanceAfter: String?) = TransactionEntity(
            id = id, amount = BigDecimal("10"), merchantName = "M$id", category = "Others",
            transactionType = TransactionType.EXPENSE, dateTime = at(id.toInt()), transactionHash = "h$id",
            balanceAfter = balanceAfter?.let(::BigDecimal)
        )
        listOf(txn(1, null), txn(2, "500"), txn(3, null)).forEach { db.transactionDao().insertTransaction(it) }

        fun row(h: Int, txnId: Long?, sms: String?, source: String?) = AccountBalanceEntity(
            bankName = "Test Bank", accountLast4 = "1111", balance = BigDecimal("100"), timestamp = at(h),
            transactionId = txnId, smsSource = sms, sourceType = source, creditLimit = BigDecimal("900")
        )
        val dao = db.accountBalanceDao()
        listOf(
            row(1, 1, "sms", "TRANSACTION"), // balance-less SMS -> derived
            row(2, 2, "sms", "TRANSACTION"), // stated balance -> anchor
            row(3, 3, null, "TRANSACTION"),  // delta row -> derived, but an anchor if it predates the rebuild
            row(4, null, null, null),        // balance notice -> anchor
            row(5, null, null, "MANUAL"),    // user set -> anchor
            row(6, 99, "sms", "TRANSACTION") // its transaction is gone -> anchor
        ).forEach { dao.insertBalance(it) }

        val normal = dao.getBalanceRowsAfter("Test Bank", "1111", at(0), frozenBefore = null)
        assertEquals(listOf(true, false, true, false, false, false), normal.map { it.derived })
        assertEquals(0, BigDecimal("900").compareTo(normal.first().creditLimit))

        val rebuild = dao.getBalanceRowsAfter("Test Bank", "1111", at(0), frozenBefore = java.time.LocalDateTime.now().plusMinutes(1))
        assertEquals(List(6) { false }, rebuild.map { it.derived }) // every survivor is an anchor (#1710)

        // A delta row created after the rebuild began is still derived.
        val midRebuild = dao.getBalanceRowsAfter("Test Bank", "1111", at(0), frozenBefore = java.time.LocalDateTime.now().minusMinutes(1))
        assertEquals(listOf(true, false, true, false, false, false), midRebuild.map { it.derived })
    }

    /** The paged read agrees with the full one and the own-row read stays on one account. */
    @Test fun pagesTheSameRowsAndFindsTheOwnRowByAccount() = runBlocking {
        val dao = db.accountBalanceDao()
        fun row(account: String, h: Int, txnId: Long?) = AccountBalanceEntity(
            bankName = "Test Bank", accountLast4 = account, balance = BigDecimal("100"), timestamp = at(h),
            transactionId = txnId, sourceType = "MANUAL"
        )
        listOf(row("1111", 1, 5), row("1111", 2, null), row("1111", 3, 5), row("2222", 1, 5))
            .forEach { dao.insertBalance(it) }

        val first = dao.getBalanceRowsAfterPage("Test Bank", "1111", at(0), null, 2)
        assertEquals(listOf(at(1), at(2)), first.map { it.timestamp })
        val next = dao.getBalanceRowsAfterPage("Test Bank", "1111", first.last().timestamp, null, 2)
        assertEquals(listOf(at(3)), next.map { it.timestamp })

        assertEquals(at(1), dao.getOwnBalanceRow("Test Bank", "1111", 5)!!.timestamp)
        assertEquals("2222", dao.getOwnBalanceRow("Test Bank", "2222", 5)!!.accountLast4)
    }

    /** #1718: a merge keeps the phone's row at an account and time it already has. */
    @Test fun insertIfAbsentKeepsTheExistingRow() = runBlocking {
        val dao = db.accountBalanceDao()
        fun row(balance: String) = AccountBalanceEntity(
            bankName = "Test Bank", accountLast4 = "1111", balance = BigDecimal(balance), timestamp = at(1), sourceType = "TRANSACTION"
        )
        dao.insertBalance(row("19700"))
        assertEquals(-1L, dao.insertBalanceIfAbsent(row("20000")))
        assertEquals(0, BigDecimal("19700").compareTo(dao.getLatestBalance("Test Bank", "1111")!!.balance))
        assertEquals(true, dao.insertBalanceIfAbsent(row("5").copy(accountLast4 = "2222")) > 0)
    }
}
