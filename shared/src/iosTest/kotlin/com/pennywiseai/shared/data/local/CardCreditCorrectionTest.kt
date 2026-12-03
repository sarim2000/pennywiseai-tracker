package com.pennywiseai.shared.data.local

import androidx.room3.Room
import androidx.room3.withWriteTransaction
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import com.pennywiseai.shared.domain.cards.LEGACY_EMIRATES_CARD_PURCHASE
import com.pennywiseai.shared.domain.cards.ReportedCardCredit
import com.pennywiseai.shared.domain.cards.parseCardCreditEvidence
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CardCreditCorrectionTest {
    private val database = Room.inMemoryDatabaseBuilder<SharedDatabase>()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.Default)
        .build()
    private val ledger = database.ledgerDao()
    private val bank = "Emirates Islamic"
    private val last4 = "1234"
    private val captured = 1_780_272_000_000L
    private val now = captured + 1_000L
    private val evidence = checkNotNull(parseCardCreditEvidence(bank, last4, null, "EI SMS", LEGACY_EMIRATES_CARD_PURCHASE, now))

    @AfterTest
    fun close() = database.close()

    @Test
    fun removesOnlyOwnedBadBalanceAndKeepsAnIndependentCheckpointAndTransactionMetadata() = runTest {
        val genuine = account(timestamp = captured - 1, amount = 35_050, currency = "AED", credit = true)
        database.accountBalanceDao().insert(genuine)
        val id = insertLegacyTransaction()
        val wrong = account(timestamp = captured, amount = 500_000, currency = "EUR", credit = false).copy(transactionId = id)
        database.accountBalanceDao().insert(wrong)
        val before = assertNotNull(database.transactionDao().getById(id))

        val proposed = assertNotNull(ledger.planCardCreditCorrection(evidence, before, now))
        assertEquals(id, proposed.checkpoint?.transactionId)
        assertTrue(proposed.saveObservation)
        assertEquals(wrong.balanceMinor, database.accountBalanceDao().getLatest(bank, last4)?.balanceMinor)
        assertTrue(database.cardDao().observeAll().first().isEmpty())
        database.withWriteTransaction { ledger.applyCardCreditCorrection(proposed, now) }

        val saved = assertNotNull(database.transactionDao().getById(id))
        assertEquals(before.copy(balanceAfterMinor = null), saved)
        assertEquals(listOf("Fixture tag"), database.tagDao().tagsOf(id).map { it.name })
        val balances = database.accountBalanceDao().observeAll().first()
        assertEquals(1, balances.size)
        assertEquals(genuine.balanceMinor, balances.single().balanceMinor)
        assertEquals("AED", balances.single().currency)
        val corrected = assertNotNull(database.cardDao().observeAll().first().single().reportedCredit)
        assertEquals(ReportedCardCredit(bank, last4, "AED", 500_000, captured), corrected)
        assertNull(ledger.planCardCreditCorrection(evidence, saved, now))
    }

    @Test
    fun leavesAnUnownedNumericallyIdenticalCheckpointUntouched() = runTest {
        val id = insertLegacyTransaction()
        database.accountBalanceDao().insert(account(captured, 500_000, "EUR", false))
        val review = assertNotNull(ledger.planCardCreditCorrection(evidence, database.transactionDao().getById(id), now))
        assertNull(review.checkpoint)
        assertFalse(review.saveObservation)
        database.withWriteTransaction { ledger.applyCardCreditCorrection(review, now) }
        assertNull(database.transactionDao().getById(id)?.balanceAfterMinor)
        assertEquals(500_000L, database.accountBalanceDao().getLatest(bank, last4)?.balanceMinor)
        assertTrue(database.cardDao().observeAll().first().isEmpty())
    }

    @Test
    fun leavesNewerCreditInPlaceAndRejectsMismatchedOrDeletedTransactions() = runTest {
        val newer = ReportedCardCredit(bank, last4, "AED", 600_000, captured + 500)
        database.withWriteTransaction { ledger.recordReportedCardCredit(newer, now) }
        val id = insertLegacyTransaction()
        database.accountBalanceDao().insert(account(captured, 500_000, "EUR", false).copy(transactionId = id))
        val row = assertNotNull(database.transactionDao().getById(id))
        assertNull(ledger.planCardCreditCorrection(evidence.copy(expectedTransactionId = id + 1), row, now))
        assertNull(ledger.planCardCreditCorrection(evidence, row.copy(isDeleted = true), now))
        assertNull(ledger.planCardCreditCorrection(evidence, row.copy(amountMinor = row.amountMinor + 1), now))
        val review = assertNotNull(ledger.planCardCreditCorrection(evidence, row, now))
        assertFalse(review.saveObservation)
        database.withWriteTransaction { ledger.applyCardCreditCorrection(review, now) }
        assertEquals(newer, database.cardDao().observeAll().first().single().reportedCredit)
        assertTrue(database.accountBalanceDao().observeAll().first().isEmpty())
    }

    @Test
    fun anEditedDateCannotReplaceAReportWithoutAnOwnedCheckpoint() = runTest {
        val olderReport = ReportedCardCredit(bank, last4, "AED", 300_000, captured - 500)
        database.withWriteTransaction { ledger.recordReportedCardCredit(olderReport, now) }
        val id = insertLegacyTransaction()
        val row = assertNotNull(database.transactionDao().getById(id))
        database.transactionDao().update(row.copy(occurredAtEpochMillis = captured + 50, updatedAtEpochMillis = now))
        val edited = assertNotNull(database.transactionDao().getById(id))
        val review = assertNotNull(ledger.planCardCreditCorrection(evidence, edited, now))
        assertFalse(review.saveObservation)
        database.withWriteTransaction { ledger.applyCardCreditCorrection(review, now) }
        assertEquals(olderReport, database.cardDao().observeAll().first().single().reportedCredit)
        assertEquals(captured + 50, database.transactionDao().getById(id)?.occurredAtEpochMillis)
    }

    private suspend fun insertLegacyTransaction(): Long {
        val row = SharedTransactionEntity(
            amountMinor = 2_000, merchantName = "Test Shop", category = "Fixture Category", transactionType = "EXPENSE",
            occurredAtEpochMillis = captured, currency = "EUR", note = "Fixture note", transactionHash = evidence.transactionHash,
            bankName = bank, accountLast4 = last4, balanceAfterMinor = 500_000
        )
        val id = database.transactionDao().insert(row)
        database.tagDao().setTags(id, listOf("Fixture tag"), now)
        return id
    }

    private fun account(timestamp: Long, amount: Long, currency: String, credit: Boolean) =
        SharedAccountBalanceEntity(bankName = bank, accountLast4 = last4, timestampEpochMillis = timestamp,
            balanceMinor = amount, currency = currency, isCreditCard = credit, createdAtEpochMillis = timestamp)
}
