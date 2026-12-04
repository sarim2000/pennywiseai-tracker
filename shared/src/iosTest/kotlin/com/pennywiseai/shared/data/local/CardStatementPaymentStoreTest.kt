package com.pennywiseai.shared.data.local

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import com.pennywiseai.shared.data.model.SharedTransactionSplit
import com.pennywiseai.shared.domain.cards.CardStatementPaymentChangeException
import com.pennywiseai.shared.domain.cards.CardStatementPayments
import com.pennywiseai.shared.domain.cards.CardStatementSettings
import com.pennywiseai.shared.domain.money.PaydayLedger
import com.pennywiseai.shared.domain.money.civilMillis
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CardStatementPaymentStoreTest {
    private val database = Room.inMemoryDatabaseBuilder<SharedDatabase>()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.Default)
        .build()
    private val ledger = database.ledgerDao()
    private val zone = TimeZone.UTC
    private val statement = LocalDate.parse("2026-07-05").civilMillis()
    private val paidAt = LocalDate.parse("2026-07-07").civilMillis()
    private val today = LocalDate.parse("2026-07-12")
    private val now = today.civilMillis()

    @AfterTest
    fun close() = database.close()

    @Test
    fun confirmingAMatchingReceiptAndRetryDoesNotRewriteAnyBalanceOrCountDuplicateProof() = runTest {
        val card = prepareLedger()
        val debit = insert(payment("fixture-debit", "EXPENSE", "Fixture Paying Bank", "0001"))
        val receipt = insert(payment("fixture-receipt", "INCOME", "Fixture Credit Card", "0002"))
        val bankBefore = database.accountBalanceDao().getLatest("Fixture Paying Bank", "0001")
        val cardBefore = database.accountBalanceDao().getLatest("Fixture Credit Card", "0002")

        ledger.linkCardStatementPayment(card, statement, debit, 3_000, receipt, now, zone)
        ledger.linkCardStatementPayment(card, statement, debit, 3_000, receipt, now, zone)
        insert(payment("fixture-duplicate-credit", "INCOME", "Fixture Credit Card", "0002"))
        val current = status()
        assertEquals(3_000L, current.paidMinor)
        assertEquals(7_000L, current.remainingMinor)
        assertFalse(current.isPartial)
        assertEquals(receipt, current.linkedPayments.single().counterpart?.transactionId)
        assertEquals(bankBefore, database.accountBalanceDao().getLatest("Fixture Paying Bank", "0001"))
        assertEquals(cardBefore, database.accountBalanceDao().getLatest("Fixture Credit Card", "0002"))

        insert(payment("fixture-ambiguous-credit", "INCOME", "Fixture Credit Card", "0002").copy(reference = null))
        assertEquals(3_000L, status().paidMinor)
        assertTrue(status().isPartial)
        insert(payment("fixture-distinct-credit", "INCOME", "Fixture Credit Card", "0002").copy(reference = "0000000011"))
        assertEquals(6_000L, status().paidMinor)
    }

    @Test
    fun protectedEditsAndCounterpartDeletionPreserveTheDebitUntilUserUnlinksIt() = runTest {
        val card = prepareLedger()
        val debit = insert(payment("fixture-debit", "EXPENSE", "Fixture Paying Bank", "0001"))
        val receipt = insert(payment("fixture-receipt", "INCOME", "Fixture Credit Card", "0002"))
        ledger.linkCardStatementPayment(card, statement, debit, 3_000, receipt, now, zone)

        val before = assertNotNull(ledger.byId(debit))
        assertFailsWith<CardStatementPaymentChangeException> { ledger.update(before.copy(amountMinor = 3_100), false, now) }
        assertFailsWith<CardStatementPaymentChangeException> { ledger.update(before.copy(occurredAtEpochMillis = paidAt + 1), false, now) }
        assertFailsWith<IllegalArgumentException> {
            ledger.replaceSplits(debit, listOf(SharedTransactionSplit("Fixture Food", 1_000), SharedTransactionSplit("Fixture Travel", 2_000)), now)
        }
        assertEquals(0, database.transactionDao().setCounting(receipt, true, false, now))
        assertEquals(0, database.transactionDao().setReimbursement(debit, "PENDING", now))

        ledger.softDelete(receipt, now)
        assertNull(ledger.cardStatementPayments().single().counterpartTransactionId)
        assertEquals(3_000L, status().paidMinor)
        assertEquals(0, ledger.unlinkCardStatementPayment(card + 1, debit))
        assertEquals(1, ledger.unlinkCardStatementPayment(card, debit))
        assertEquals(0L, status().paidMinor)
        assertEquals(before, ledger.byId(debit))
    }

    @Test
    fun rejectsInvalidSourcesAndRetainsOlderConfirmedLinksAfterStatementRollover() = runTest {
        val card = prepareLedger()
        val debit = insert(payment("fixture-debit", "EXPENSE", "Fixture Paying Bank", "0001"))
        val expense = insert(payment("fixture-card-spend", "CREDIT", "Fixture Credit Card", "0002"))
        val foreign = insert(payment("fixture-foreign", "EXPENSE", "Fixture Paying Bank", "0001").copy(currency = "USD"))
        assertFailsWith<IllegalArgumentException> { ledger.linkCardStatementPayment(card, statement, debit, 2_999, null, now, zone) }
        assertFailsWith<IllegalArgumentException> { ledger.linkCardStatementPayment(card, statement, expense, 3_000, null, now, zone) }
        assertFailsWith<IllegalArgumentException> { ledger.linkCardStatementPayment(card, statement, foreign, 3_000, null, now, zone) }
        assertTrue(ledger.cardStatementPayments().isEmpty())

        ledger.linkCardStatementPayment(card, statement, debit, 3_000, null, now, zone)
        val nextStatement = LocalDate.parse("2026-07-10").civilMillis()
        ledger.writeCardStatement("Fixture Credit Card", "0002", "JOD", settings(nextStatement), now)
        assertEquals(0L, status().paidMinor)
        assertEquals(statement, status().linkedPayments.single().statementDateEpochMillis)
        ledger.softDelete(debit, now)
        assertTrue(ledger.cardStatementPayments().isEmpty())
    }

    @Test
    fun aReceiptBeforeCloseCannotBeReappliedAndAnInactiveCardStillOwesItsRecordedBill() = runTest {
        val card = prepareLedger()
        val debit = insert(payment("fixture-debit", "EXPENSE", "Fixture Paying Bank", "0001"))
        val earlyReceipt = insert(payment("fixture-early-receipt", "INCOME", "Fixture Credit Card", "0002")
            .copy(occurredAtEpochMillis = statement + 22 * 3_600_000L))
        assertFailsWith<IllegalArgumentException> {
            ledger.linkCardStatementPayment(card, statement, debit, 3_000, earlyReceipt, now, zone)
        }
        assertEquals(0L, status().paidMinor)
        assertTrue(ledger.cardStatementPayments().isEmpty())

        ledger.writeManagedCard(card, "0002", "CREDIT", "Fixture Credit Card", null, false, now)
        assertFailsWith<IllegalArgumentException> {
            ledger.linkCardStatementPayment(card, statement, debit, 3_000, null, now, zone)
        }
        insert(payment("fixture-post-close-credit", "INCOME", "Fixture Credit Card", "0002"))
        val cards = database.cardDao().listCreditCards()
        val accounts = database.accountBalanceDao().getDistinctAccounts()
        val start = assertNotNull(PaydayLedger.paymentStart(cards, zone))
        val incoming = database.transactionDao().incomingCardPaymentCandidates(start, now)
        assertEquals(7_000L, CardStatementPayments.statuses(cards, accounts, incoming, emptyList(), today, zone).single().remainingMinor)
        val payday = PaydayLedger.read(today, zone, accounts, emptyList(), emptyList(), cards, incoming).single()
        assertEquals(1, payday.billsCount)
        assertEquals(2_000L, payday.lowestMinor)
    }

    private suspend fun prepareLedger(): Long {
        ledger.saveAccount(account("Fixture Paying Bank", "0001", false))
        ledger.saveAccount(account("Fixture Credit Card", "0002", true))
        ledger.writeCardStatement("Fixture Credit Card", "0002", "JOD", settings(statement), now)
        return database.cardDao().listCreditCards().single().id
    }

    private fun account(bank: String, suffix: String, card: Boolean) = SharedAccountBalanceEntity(
        bankName = bank, accountLast4 = suffix, timestampEpochMillis = statement,
        balanceMinor = 12_000, isCreditCard = card, currency = "JOD", createdAtEpochMillis = statement
    )

    private fun settings(date: Long) = CardStatementSettings(statementDateEpochMillis = date, statementAmountMinor = 10_000, dueDay = 20)

    private fun payment(hash: String, type: String, bank: String, suffix: String) = SharedTransactionEntity(
        amountMinor = 3_000, merchantName = "Fixture payment", category = "Others", transactionType = type,
        occurredAtEpochMillis = paidAt, currency = "JOD", bankName = bank, accountLast4 = suffix,
        transactionHash = hash, reference = "0000000001"
    )

    private suspend fun insert(row: SharedTransactionEntity): Long = ledger.insert(row, false, now, null, null)

    private suspend fun status() = CardStatementPayments.statuses(
        database.cardDao().listCreditCards(), database.accountBalanceDao().getDistinctAccounts(),
        database.transactionDao().incomingCardPaymentCandidates(paidAt, now) + ledger.cardStatementPaymentTransactions(),
        ledger.cardStatementPayments(), today, zone
    ).single()
}
