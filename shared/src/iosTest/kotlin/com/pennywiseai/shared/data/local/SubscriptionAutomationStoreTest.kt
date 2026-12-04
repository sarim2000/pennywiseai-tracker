package com.pennywiseai.shared.data.local

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity
import com.pennywiseai.shared.data.local.entity.SharedSubscriptionEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import com.pennywiseai.shared.data.util.currentTimeMillis
import com.pennywiseai.shared.domain.money.SubscriptionRecognition
import com.pennywiseai.shared.domain.usecase.ScopedSubscriptionAutomation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SubscriptionAutomationStoreTest {
    private val database = Room.inMemoryDatabaseBuilder<SharedDatabase>()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.Default)
        .build()
    private val zone = TimeZone.currentSystemDefault()
    private val due = on(4, 3)
    private val now = due + 43_200_000L
    private val subscriptions = database.subscriptionDao()
    private val automation = ScopedSubscriptionAutomation(database = { database }, clock = { now })

    @AfterTest
    fun close() = database.close()

    @Test
    fun ambiguityPreventsAnAdvanceAndAnExactMatchReplaysWithoutAnotherWrite() = runTest {
        database.accountBalanceDao().insert(
            SharedAccountBalanceEntity(
                bankName = "Test Bank", accountLast4 = "4242", timestampEpochMillis = now,
                balanceMinor = 89_001, currency = "JOD", createdAtEpochMillis = now
            )
        )
        val id = subscriptions.upsert(subscription())
        val posted = post(1_005, at = due + 1)
        val duplicate = post(1_005, at = due + 2)
        post(1_005, currency = "USD")
        post(1_005, type = "INCOME")
        post(1_005, last4 = "4141")
        post(1_005, hash = "recurring:fixture")
        assertEquals(0, automation.reconcile())
        assertEquals(due, subscriptions.getById(id)?.nextPaymentEpochMillis)
        database.transactionDao().softDelete(duplicate, now)
        assertEquals(1, automation.reconcile())
        assertEquals(0, automation.reconcile())
        val updated = subscriptions.getById(id)!!
        assertEquals(due + 1, updated.lastPaidAtEpochMillis)
        assertEquals(on(5, 3), updated.nextPaymentEpochMillis)
        val sameBill = subscriptions.upsert(subscription())
        assertEquals(0, automation.reconcile())
        assertNull(subscriptions.getById(sameBill)?.lastPaidAtEpochMillis)
        assertEquals(1_005L, database.transactionDao().getById(posted)?.amountMinor)
        assertEquals(5, database.transactionDao().observeTransactions().first().size)
        assertEquals(89_001L, database.accountBalanceDao().getLatest("Test Bank", "4242")?.balanceMinor)
    }

    @Test
    fun incomeWithTheSameSourceDoesNotPreventAnExpenseMatchOrPostTransactions() = runTest {
        val expense = subscriptions.upsert(subscription())
        val income = subscriptions.upsert(subscription().copy(direction = "INCOME", automaticallyMatch = false))
        post(1_005, type = "INCOME")
        post(1_005, type = "EXPENSE")

        assertEquals(1, automation.reconcile())
        assertEquals(on(5, 3), subscriptions.getById(expense)?.nextPaymentEpochMillis)
        assertEquals(due, subscriptions.getById(income)?.nextPaymentEpochMillis)
        assertFalse(database.ledgerDao().completeBill(income, due, on(5, 3), 1_005, "JOD", true, now))
        assertEquals(2, database.transactionDao().observeTransactions().first().size)
    }

    @Test
    fun reminderSkipMovesOnlyTheExactExpenseCycleWithoutLoggingOrMarkingPaid() = runTest {
        val original = subscription().copy(lastPaidAtEpochMillis = on(3, 3))
        val id = subscriptions.upsert(original)
        val ledger = database.ledgerDao()
        assertFalse(ledger.skipBill(id, due, original.createdAtEpochMillis, original.updatedAtEpochMillis + 1, now) { true })
        assertFalse(ledger.skipBill(id, due, original.createdAtEpochMillis, original.updatedAtEpochMillis, now) { false })
        assertTrue(ledger.skipBill(id, due, original.createdAtEpochMillis, original.updatedAtEpochMillis, now) { true })
        assertFalse(ledger.skipBill(id, due, original.createdAtEpochMillis, original.updatedAtEpochMillis, now) { true })

        val current = assertNotNull(subscriptions.getById(id))
        assertEquals(on(5, 3), current.nextPaymentEpochMillis)
        assertEquals(original.lastPaidAtEpochMillis, current.lastPaidAtEpochMillis)
        assertTrue(database.transactionDao().observeTransactions().first().isEmpty())
        subscriptions.deleteById(id)
        assertFalse(ledger.skipBill(id, on(5, 3), current.createdAtEpochMillis, current.updatedAtEpochMillis, now) { true })
    }

    @Test
    fun reminderPaymentRejectsEditedBillsAndRollsBackAnExpiredApproval() = runTest {
        val original = subscription()
        val id = subscriptions.upsert(original)
        val ledger = database.ledgerDao()
        val edited = original.copy(id = id, merchantName = "Renamed Fixture", updatedAtEpochMillis = original.updatedAtEpochMillis + 1)
        subscriptions.update(edited)
        assertFalse(ledger.completeBill(id, due, on(5, 3), 1_005, "JOD", true, now,
            expectedCreated = original.createdAtEpochMillis, expectedRevision = original.updatedAtEpochMillis))

        var checks = 0
        assertFailsWith<IllegalStateException> {
            ledger.completeBill(id, due, on(5, 3), 1_005, "JOD", true, now,
                expectedCreated = edited.createdAtEpochMillis, expectedRevision = edited.updatedAtEpochMillis,
                isAuthorized = { checks++ == 0 })
        }
        assertEquals(edited, subscriptions.getById(id))
        assertTrue(database.transactionDao().observeTransactions().first().isEmpty())
        assertTrue(ledger.completeBill(id, due, on(5, 3), 1_005, "JOD", true, now,
            expectedCreated = edited.createdAtEpochMillis, expectedRevision = edited.updatedAtEpochMillis))
        assertFalse(ledger.completeBill(id, due, on(5, 3), 1_005, "JOD", true, now,
            expectedCreated = edited.createdAtEpochMillis, expectedRevision = edited.updatedAtEpochMillis))
        assertEquals(1_005L, database.transactionDao().observeTransactions().first().single().transaction.amountMinor)
    }

    @Test
    fun aReminderWinningTheRaceSettlesAnAlreadyPostedExactChargeWithoutAnotherExpense() = runTest {
        val original = subscription()
        val id = subscriptions.upsert(original)
        val postedJod = post(1_005, at = due + 1)
        val postedUsd = post(1_005, currency = "USD", at = due + 2)
        val ledger = database.ledgerDao()

        assertFalse(ledger.skipBill(id, due, original.createdAtEpochMillis, original.updatedAtEpochMillis, now) { true })
        assertEquals(due, subscriptions.getById(id)?.nextPaymentEpochMillis)
        assertTrue(ledger.completeBill(id, due, on(5, 3), 1_005, "JOD", true, now,
            expectedCreated = original.createdAtEpochMillis, expectedRevision = original.updatedAtEpochMillis))
        val settled = assertNotNull(subscriptions.getById(id))
        assertEquals(due + 1, settled.lastPaidAtEpochMillis)
        assertEquals(on(5, 3), settled.nextPaymentEpochMillis)
        assertEquals(1_005L, settled.amountMinor)
        assertEquals("JOD", settled.currency)
        assertEquals(setOf(postedJod, postedUsd), database.transactionDao().observeTransactions().first().map { it.transaction.id }.toSet())
        assertEquals(0, automation.reconcile())
    }

    @Test
    fun twoExactDueChargesKeepBothReminderActionsBlockedForReview() = runTest {
        val original = subscription()
        val id = subscriptions.upsert(original)
        val first = post(1_005, at = due + 1)
        val second = post(1_005, at = due + 2)
        val ledger = database.ledgerDao()

        assertFalse(ledger.completeBill(id, due, on(5, 3), 1_005, "JOD", true, now,
            expectedCreated = original.createdAtEpochMillis, expectedRevision = original.updatedAtEpochMillis))
        assertFalse(ledger.skipBill(id, due, original.createdAtEpochMillis, original.updatedAtEpochMillis, now) { true })
        assertFalse(ledger.completeBill(id, due, on(5, 3), 1_005, "JOD", false, now,
            expectedCreated = original.createdAtEpochMillis, expectedRevision = original.updatedAtEpochMillis))

        assertEquals(original.copy(id = id), subscriptions.getById(id))
        assertEquals(setOf(first, second), database.transactionDao().observeTransactions().first().map { it.transaction.id }.toSet())
    }

    @Test
    fun oneDueChargeWithACompetingBillDoesNotCreateAnExpenseOrAdvanceEitherCycle() = runTest {
        val original = subscription()
        val id = subscriptions.upsert(original)
        val competing = subscriptions.upsert(original.copy(amountMinor = 1_100))
        val posted = post(1_005, at = due + 1)
        val ledger = database.ledgerDao()

        assertFalse(ledger.completeBill(id, due, on(5, 3), 1_005, "JOD", true, now,
            expectedCreated = original.createdAtEpochMillis, expectedRevision = original.updatedAtEpochMillis))
        assertFalse(ledger.skipBill(id, due, original.createdAtEpochMillis, original.updatedAtEpochMillis, now) { true })

        assertEquals(due, subscriptions.getById(id)?.nextPaymentEpochMillis)
        assertEquals(due, subscriptions.getById(competing)?.nextPaymentEpochMillis)
        assertEquals(posted, database.transactionDao().observeTransactions().first().single().transaction.id)
    }

    @Test
    fun reminderProofUsesTheWriterClockForAChargeThatJustArrived() = runTest {
        val receivedAt = currentTimeMillis() - 1
        val currentDue = SubscriptionRecognition.day(receivedAt, zone).atStartOfDayIn(zone).toEpochMilliseconds()
        val original = subscription().copy(nextPaymentEpochMillis = currentDue)
        val id = subscriptions.upsert(original)
        val posted = post(1_005, at = receivedAt)
        val next = assertNotNull(SubscriptionRecognition.nextDue(original, zone))
        val ledger = database.ledgerDao()

        assertTrue(ledger.completeBill(id, currentDue, next, 1_005, "JOD", true, now = null,
            expectedCreated = original.createdAtEpochMillis, expectedRevision = original.updatedAtEpochMillis))
        assertEquals(receivedAt, subscriptions.getById(id)?.lastPaidAtEpochMillis)
        assertEquals(posted, database.transactionDao().observeTransactions().first().single().transaction.id)
    }

    @Test
    fun reconciliationWinningTheRaceMakesBothReminderActionsStale() = runTest {
        val original = subscription()
        val id = subscriptions.upsert(original)
        val posted = post(1_005)
        val ledger = database.ledgerDao()

        assertEquals(1, automation.reconcile())
        assertFalse(ledger.completeBill(id, due, on(5, 3), 1_005, "JOD", true, now,
            expectedCreated = original.createdAtEpochMillis, expectedRevision = original.updatedAtEpochMillis))
        assertFalse(ledger.skipBill(id, due, original.createdAtEpochMillis, original.updatedAtEpochMillis, now) { true })
        assertEquals(posted, database.transactionDao().observeTransactions().first().single().transaction.id)
        assertEquals(on(5, 3), subscriptions.getById(id)?.nextPaymentEpochMillis)
    }

    @Test
    fun aChangedPriceStaysPendingUntilTheUserConfirmsIt() = runTest {
        val id = subscriptions.upsert(subscription())
        post(1_250)
        assertEquals(0, automation.reconcile())
        assertEquals(1_005L, subscriptions.getById(id)?.amountMinor)
        val review = automation.insights().payments.single()
        assertTrue(review.priceChanged)
        assertNull(automation.confirm(review, updatePrice = true))
        assertEquals(1_250L, subscriptions.getById(id)?.amountMinor)
        assertEquals(on(5, 3), subscriptions.getById(id)?.nextPaymentEpochMillis)
        assertNotNull(automation.confirm(review, updatePrice = false))
        assertTrue(automation.insights().payments.isEmpty())
        assertEquals(1, database.transactionDao().observeTransactions().first().size)
    }

    @Test
    fun trackingAReviewedSuggestionCreatesOnlyOneSubscription() = runTest {
        post(1_005, at = on(1, 31))
        post(1_005, at = on(2, 28))
        post(1_005, at = on(3, 31))
        val suggestion = automation.insights().suggestions.single()
        assertTrue(subscriptions.list().isEmpty())
        assertNull(automation.track(suggestion))
        assertNotNull(automation.track(suggestion))
        assertTrue(automation.insights().suggestions.isEmpty())
        val result = subscriptions.list().single()
        assertFalse(result.automaticallyMatch)
        assertEquals("JOD", result.currency)
        assertEquals("4242", result.accountLast4)
        assertEquals(31, result.billingAnchorDay)
        assertEquals(on(4, 30), result.nextPaymentEpochMillis)
        assertEquals(3, database.transactionDao().observeTransactions().first().size)
    }

    @Test
    fun boundSubscriptionsFollowAMergedAndRenamedFundingAccount() = runTest {
        val balances = database.accountBalanceDao()
        val source = SharedAccountBalanceEntity(
            bankName = "Test Bank", accountLast4 = "4242", timestampEpochMillis = now,
            balanceMinor = 89_001, currency = "JOD", createdAtEpochMillis = now
        )
        balances.insert(source)
        balances.insert(source.copy(bankName = "Test Destination", accountLast4 = "4646"))
        val bound = subscriptions.upsert(subscription())
        val bankOnly = subscriptions.upsert(subscription().copy(accountLast4 = null, merchantName = "Other Fixture"))

        database.ledgerDao().mergeAccounts("Test Bank", "4242", "Test Destination", "4646")
        assertEquals("Test Destination", subscriptions.getById(bound)?.bankName)
        assertEquals("4646", subscriptions.getById(bound)?.accountLast4)
        assertTrue(subscriptions.getById(bound)!!.updatedAtEpochMillis > subscription().updatedAtEpochMillis)
        database.ledgerDao().renameAccountKeepingCaptureAliases("Test Destination", "Test Renamed", "4646")
        assertEquals("Test Renamed", subscriptions.getById(bound)?.bankName)
        assertEquals("Test Bank", subscriptions.getById(bankOnly)?.bankName)
        assertNull(subscriptions.getById(bankOnly)?.accountLast4)

        post(1_005, last4 = "4646", bank = "Test Renamed")
        assertEquals(1, automation.reconcile())
        assertEquals(on(5, 3), subscriptions.getById(bound)?.nextPaymentEpochMillis)
    }

    private fun subscription() = SharedSubscriptionEntity(
        merchantName = "Test Media", amountMinor = 1_005, currency = "JOD",
        category = "Entertainment", bankName = "Test Bank", accountLast4 = "4242",
        nextPaymentEpochMillis = due, billingCadence = "MONTHLY", billingAnchorDay = 3, automaticallyMatch = true,
        createdAtEpochMillis = due - 86_400_000, updatedAtEpochMillis = due - 86_400_000
    )

    private suspend fun post(
        amount: Long,
        currency: String = "JOD",
        type: String = "EXPENSE",
        last4: String = "4242",
        at: Long = due + 1,
        hash: String? = null,
        bank: String = "Test Bank"
    ): Long = database.transactionDao().insert(
        SharedTransactionEntity(
            merchantName = "Test Media", amountMinor = amount, currency = currency, transactionType = type,
            category = "Entertainment", bankName = bank, accountLast4 = last4,
            occurredAtEpochMillis = at, transactionHash = hash
        )
    )

    private fun on(month: Int, day: Int): Long =
        LocalDate(2026, month, day).atStartOfDayIn(zone).toEpochMilliseconds()
}
