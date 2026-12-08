package com.pennywiseai.shared.data.local

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.shared.data.local.dao.DuplicateSmsTransactionException
import com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity
import com.pennywiseai.shared.data.local.entity.SharedUnrecognizedSmsEntity
import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.model.SharedTransactionType
import com.pennywiseai.shared.data.repository.RoomSharedTransactionRepository
import com.pennywiseai.shared.domain.usecase.AiSmsValidator
import com.pennywiseai.shared.domain.usecase.CreateManualTransactionUseCase
import com.pennywiseai.shared.domain.usecase.ManualTransactionInput
import com.pennywiseai.shared.domain.usecase.TransactionMutationResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The bank texts waiting for review, on a real Room database. Synthetic values. */
class UnrecognizedSmsQueueTest {
    private val db = Room.inMemoryDatabaseBuilder<SharedDatabase>()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.Default)
        .build()
    private val queue = db.unrecognizedSmsDao()
    private val transactions = RoomSharedTransactionRepository(db.transactionDao(), db.ledgerDao())
    private val create = CreateManualTransactionUseCase(transactions)

    @AfterTest
    fun close() = db.close()

    private fun row(body: String, sender: String = "") =
        SharedUnrecognizedSmsEntity(sender = sender, smsBody = body, receivedAtEpochMillis = 1_000L, createdAtEpochMillis = 1_000L)

    private val input = ManualTransactionInput(
        amountMinor = 10_005L, merchantName = "Test Shop", category = "Food", currency = "JOD",
        transactionType = SharedTransactionType.EXPENSE, occurredAtEpochMillis = 1_000L,
        bankName = "Test Wallet", accountLast4 = "0001"
    )

    private suspend fun waitingId() = queue.getVisible().single().id

    @Test
    fun theSameTextIsHeldOnceWithOrWithoutASender() = runTest {
        assertTrue(queue.insertIfNew(row("Test Bank: JOD 1.000 sent")))
        assertFalse(queue.insertIfNew(row("Test Bank: JOD 1.000 sent", sender = "TESTBANK")))
        assertTrue(queue.insertIfNew(row("Test Bank: JOD 2.000 sent")))
        assertEquals(2, queue.countVisible())
    }

    @Test
    fun addingFromATextSavesTheRowAndRemovesTheTextTogether() = runTest {
        queue.insertIfNew(row("Test Bank: JOD 10.005 sent"))
        db.ledgerDao().saveAccount(
            SharedAccountBalanceEntity(
                bankName = "Test Wallet", accountLast4 = "0001", timestampEpochMillis = 1L, balanceMinor = 100_000L,
                accountType = "SAVINGS", currency = "JOD", createdAtEpochMillis = 1L
            )
        )
        val id = waitingId()

        assertIs<TransactionMutationResult.Success>(create.execute(input, resolvesUnrecognizedSmsId = id))
        // A second tap finds the text gone and saves nothing more.
        assertIs<TransactionMutationResult.NotFound>(create.execute(input, resolvesUnrecognizedSmsId = id))

        assertEquals(0, queue.countVisible())
        assertEquals(1, transactions.observeTransactions().first().size)
        assertEquals(89_995L, db.accountBalanceDao().getLatest("Test Wallet", "0001")?.balanceMinor)
    }

    @Test
    fun anAddedTextLeavesOnlyItsFingerprint() = runTest {
        queue.insertIfNew(row("Test Bank: JOD 10.005 sent"))
        val id = waitingId()

        val body = queue.bodyOf(id)
        assertEquals("Test Bank: JOD 10.005 sent", body)
        assertIs<TransactionMutationResult.Success>(create.execute(input, resolvesUnrecognizedSmsId = id, smsBody = body))

        assertEquals(null, queue.bodyOf(id))
        val saved = transactions.observeTransactions().first().single()
        assertEquals(AiSmsValidator.aiTransactionHash("Test Bank: JOD 10.005 sent"), saved.transactionHash)
    }

    @Test
    fun anAutomaticSaveClaimsTheHeldCopyBeforeAStaleReviewCanAddIt() = runTest {
        val body = "Test Bank: JOD 1.000 sent"
        queue.insertIfNew(row(body))
        val heldId = waitingId()
        queue.insertIfNew(row("Test Bank: JOD 2.000 sent"))

        // The bank parser's fingerprint differs from the reviewed body fingerprint.
        val id = transactions.insert(automaticRow("parser-hash"), sourceSmsBody = body)
        assertIs<TransactionMutationResult.NotFound>(create.execute(input, resolvesUnrecognizedSmsId = heldId, smsBody = body))

        assertEquals(listOf("Test Bank: JOD 2.000 sent"), queue.getVisible().map { it.smsBody })
        assertEquals(id, transactions.observeTransactions().first().single().id)
    }

    @Test
    fun anAutomaticImportCannotReplaceTheReviewedRowThatWonTheRace() = runTest {
        val body = "Test Bank: JOD 10.005 sent"
        queue.insertIfNew(row(body))
        val result = assertIs<TransactionMutationResult.Success>(
            create.execute(input, resolvesUnrecognizedSmsId = waitingId(), smsBody = body)
        )

        // Both a bank parser and the AI might have completed their reads before the save above.
        for (hash in listOf("parser-hash", AiSmsValidator.aiTransactionHash(body))) {
            assertFailsWith<DuplicateSmsTransactionException> {
                transactions.insert(automaticRow(hash), sourceSmsBody = body)
            }
        }

        val saved = transactions.observeTransactions().first().single()
        assertEquals(result.transactionId, saved.id)
        assertEquals(input.merchantName, saved.merchantName)
        assertEquals(-10_005L, db.accountBalanceDao().getLatest("Test Wallet", "0001")?.balanceMinor)
    }

    private fun automaticRow(hash: String) = SharedTransaction(
        amountMinor = 1_000L,
        merchantName = "Automatic",
        category = "Food",
        transactionType = SharedTransactionType.EXPENSE,
        occurredAtEpochMillis = 1_000L,
        currency = "JOD",
        transactionHash = hash
    )

    @Test
    fun aDismissedTextCanNoLongerBeAdded() = runTest {
        queue.insertIfNew(row("Test Bank: JOD 10.005 sent"))
        val id = waitingId()

        assertEquals(1, queue.delete(id))
        assertEquals(0, queue.delete(id)) // dismissing twice is harmless

        assertIs<TransactionMutationResult.NotFound>(create.execute(input, resolvesUnrecognizedSmsId = id))
        assertEquals(0, transactions.observeTransactions().first().size)
        // Nothing opened either: the write rolled back before the account.
        assertEquals(null, db.accountBalanceDao().getLatest("Test Wallet", "0001"))
    }

    @Test
    fun aRefusedAddKeepsTheText() = runTest {
        queue.insertIfNew(row("Test Bank: USD 5.00 sent"))
        db.ledgerDao().saveAccount(
            SharedAccountBalanceEntity(
                bankName = "Test Wallet", accountLast4 = "0001", timestampEpochMillis = 1L, balanceMinor = 100_000L,
                accountType = "SAVINGS", currency = "JOD", createdAtEpochMillis = 1L
            )
        )

        // A USD row on a JOD manual account is refused; the text stays for another try.
        val usd = input.copy(amountMinor = 500L, currency = "USD")
        assertIs<TransactionMutationResult.ValidationError>(create.execute(usd, resolvesUnrecognizedSmsId = waitingId()))
        assertEquals(1, queue.countVisible())
    }

    @Test
    fun removeAllClearsTheList() = runTest {
        queue.insertIfNew(row("Test Bank: JOD 1.000 sent"))
        queue.insertIfNew(row("Test Bank: JOD 2.000 sent"))
        queue.deleteAll()
        assertEquals(0, queue.countVisible())
    }
}
