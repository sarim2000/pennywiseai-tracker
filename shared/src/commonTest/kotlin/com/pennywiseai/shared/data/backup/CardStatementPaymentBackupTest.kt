package com.pennywiseai.shared.data.backup

import com.pennywiseai.shared.data.local.entity.SharedCardEntity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CardStatementPaymentBackupTest {
    @Test
    fun rejectsEditedOrAmbiguousLedgerPositionsAndKeepsAnOptionalReceipt() {
        val archive = cardStatementArchive()
        val extras = assertNotNull(archive.extras)
        val payment = assertNotNull(extras.cardStatementPayments).single()
        assertTrue(archive.hasValidCardStatementPayments())
        assertTrue(archive.copy(extras = extras.copy(cardStatementPayments = listOf(
            payment.copy(counterpartTransactionIndex = null)
        ))).hasValidCardStatementPayments())
        val incompatible = listOf(
            payment.copy(sourceTransactionIndex = -1),
            payment.copy(counterpartTransactionIndex = 0),
            payment.copy(currency = "USD"),
            payment.copy(amountMinor = payment.amountMinor - 1),
            payment.copy(statementDateEpochMillis = payment.statementDateEpochMillis + 1)
        )
        incompatible.forEach {
            assertFalse(archive.copy(extras = extras.copy(cardStatementPayments = listOf(it))).hasValidCardStatementPayments())
        }
        assertFalse(archive.copy(extras = extras.copy(cardStatementPayments = listOf(payment, payment))).hasValidCardStatementPayments())
        assertFalse(archive.copy(extras = extras.copy(cards = emptyList())).hasValidCardStatementPayments())
    }

    @Test
    fun rejectsAnArchivedReceiptCreditedBeforeAnyPossibleClosingWindow() {
        val archive = cardStatementArchive()
        val (debit, receipt) = archive.transactions
        val early = receipt.copy(occurredAtEpochMillis = statementDay + 6 * 60 * 60 * 1_000L)
        assertFalse(archive.copy(transactions = listOf(debit, early)).hasValidCardStatementPayments())
    }

    @Test
    fun portableAndroidExportKeepsTheUnderlyingTransactionsAndCountsTheMissingAnnotation() {
        val archive = cardStatementArchive()
        val export = SharedAndroidBackupWriter.encode(
            SharedBackupExport(archive, listOf(401, 802)),
            "decafbad-0000-0000-0000-000000000001",
            "UTC",
            statementDay + 3 * dayMillis
        )
        assertEquals(1, export.omittedSections["card statement payment links"])
        val imported = assertNotNull(SharedAndroidBackupReader.parse(assertNotNull(export.json), "UTC").snapshot)
        assertNull(imported.extras?.cardStatementPayments)
        assertEquals(archive.transactions.map { it.transactionHash }, imported.transactions.map { it.transactionHash })
        assertEquals(archive.transactions.map { it.amountMinor }, imported.transactions.map { it.amountMinor })
        assertEquals(archive.transactions.map { it.occurredAtEpochMillis }, imported.transactions.map { it.occurredAtEpochMillis })
    }
}

private const val statementDay = 1_780_272_000_000L
private const val dayMillis = 86_400_000L

internal fun cardStatementArchive(): SharedBackupSnapshot {
    val debitDate = statementDay + 2 * dayMillis + 12 * 60 * 60 * 1_000L
    val debit = SharedBackupTransaction(
        merchantName = "Test Card Payment", category = "Others", amountMinor = 10_005, currency = "JOD",
        transactionType = "EXPENSE", occurredAtEpochMillis = debitDate, note = null, bankName = "Test Deposit Bank",
        accountLast4 = "8001", transactionHash = "test-card-debit", reference = null, balanceAfterMinor = null
    )
    val receipt = debit.copy(
        merchantName = "Test Card Receipt", transactionType = "INCOME", occurredAtEpochMillis = debitDate + 60_000,
        bankName = "Test Card Bank", accountLast4 = "9001", transactionHash = "test-card-receipt"
    )
    return SharedBackupSnapshot(
        categories = emptyList(), accounts = emptyList(), budgets = emptyList(), transactions = listOf(debit, receipt),
        extras = SharedBackupExtras(
            cards = listOf(SharedCardEntity(
                cardLast4 = "9001", bankName = "Test Card Bank", currency = "JOD",
                createdAtEpochMillis = statementDay, updatedAtEpochMillis = statementDay,
                statementDateEpochMillis = statementDay + 30 * dayMillis, statementAmountMinor = 20_005
            )),
            cardStatementPayments = listOf(SharedBackupCardStatementPayment(
                "Test Card Bank", "9001", "JOD", statementDay, 10_005, 0, 1
            ))
        )
    )
}
