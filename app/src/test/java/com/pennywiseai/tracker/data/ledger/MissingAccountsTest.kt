package com.pennywiseai.tracker.data.ledger

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.statement.StatementTableParser
import com.pennywiseai.tracker.presentation.common.filterTrackedTransactionsByAccount
import com.pennywiseai.tracker.presentation.transactions.TransactionDetailViewModel.AccountInfo
import com.pennywiseai.tracker.presentation.transactions.accountQuestionFor
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

/** #801: "Which account was this?" */
class MissingAccountsTest {
    private val txn = TransactionEntity(
        id = 1, amount = BigDecimal("40"), merchantName = "Store A", category = "Others",
        transactionType = TransactionType.EXPENSE, dateTime = LocalDateTime.of(2026, 1, 1, 10, 0),
        transactionHash = "h", bankName = "Test Bank", smsBody = "test sms"
    )

    private fun balance(last4: String, bank: String = "Test Bank", currency: String = "INR", card: Boolean = false) =
        AccountBalanceEntity(
            bankName = bank, accountLast4 = last4, balance = BigDecimal.ZERO, currency = currency,
            isCreditCard = card, timestamp = LocalDateTime.of(2026, 1, 1, 0, 0)
        )

    private fun ask(t: TransactionEntity, vararg all: AccountBalanceEntity, hidden: Set<String> = emptySet()) =
        accountQuestionFor(
            t, all.filter { it.accountLast4 !in hidden }.map { AccountInfo(it.bankName, it.accountLast4, it.accountLast4, it.isCreditCard) },
            all.toList()
        )

    @Test
    fun `only banks with a numbered account are asked about, and never a wallet`() {
        val keys = listOf("Test Bank_1234", "Test Bank_", "Cash_", "Mixed_WALLET", "Mixed_1111", "PhonePe Wallet_2222", "Unnamed_XXXX")
        assertEquals(setOf("Test Bank"), MissingAccounts.banks(keys))
    }

    @Test
    fun `the list shows just the payments missing an account`() {
        val rows = listOf(
            txn, txn.copy(id = 2, accountNumber = "1234"), txn.copy(id = 3, smsBody = null),
            txn.copy(id = 4, transactionType = TransactionType.TRANSFER), txn.copy(id = 5, bankName = "Other"), txn.copy(id = 6, accountNumber = ""),
            txn.copy(id = 7, smsSender = "Slice PDF")
        )
        fun listed(ignored: Set<String> = emptySet()) = filterTrackedTransactionsByAccount(
            rows, MissingAccounts.FILTER_KEY, null, ignored, mapOf(1L to setOf("Test Bank_1234"))
        ).map { it.id }
        assertEquals(listOf(1L, 6L), listed())
        assertEquals(emptyList<Long>(), listed(setOf("Test Bank_1234")))
    }

    @Test
    fun `the count in the database is of the same rows`() = kotlinx.coroutines.runBlocking {
        val db = androidx.room3.Room.inMemoryDatabaseBuilder(
            io.mockk.mockk<android.content.Context>(relaxed = true).also { io.mockk.every { it.applicationContext } returns it },
            com.pennywiseai.tracker.data.database.PennyWiseDatabase::class.java
        ).setDriver(androidx.sqlite.driver.bundled.BundledSQLiteDriver()).build()
        try {
            val rows = listOf(
                txn, txn.copy(accountNumber = ""), txn.copy(smsSender = "TESTBK"), txn.copy(accountNumber = "1234"),
                txn.copy(smsBody = null), txn.copy(isDeleted = true), txn.copy(transactionType = TransactionType.TRANSFER),
                txn.copy(smsSender = "Slice PDF"), txn.copy(smsSender = com.pennywiseai.tracker.data.statement.StatementTableParser.STATEMENT_SENDER)
            ).mapIndexed { i, row -> row.copy(id = 0, transactionHash = "h$i") }
            rows.forEach { db.transactionDao().insertTransaction(it) }
            val counted = db.transactionDao().observeMissingAccountCounts(StatementTableParser.STATEMENT_SENDER).first()
            assertEquals(3, counted.single().count)
            assertEquals(3, rows.count { MissingAccounts.isMissing(it, setOf("Test Bank")) })
        } finally {
            db.close()
        }
    }

    @Test
    fun `the bank's accounts come first, and only a sole one can be remembered`() {
        val sole = ask(txn, balance("9", bank = "Other"), balance("1234"))!!
        assertEquals(listOf("1234", "9"), sole.accounts.map { it.accountLast4 })
        assertEquals("1234", sole.rememberable?.accountLast4)

        assertNull(ask(txn, balance("1234"), balance("5678"))!!.rememberable)
        assertNull(ask(txn, balance("1234"), balance("5678"), hidden = setOf("5678"))!!.rememberable)
        assertNull(ask(txn, balance("1234", card = true))!!.rememberable)
        assertNull(ask(txn.copy(currency = "USD"), balance("1234"))!!.rememberable)
        assertNull(ask(txn, balance("9", bank = "Other")))
        assertNull(ask(txn.copy(accountNumber = "1234"), balance("1234")))
    }
}
