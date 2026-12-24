package com.pennywiseai.tracker.domain.usecase

import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.repository.SubscriptionRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkStatic
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

/** Linking a charge at another price (a plan switch) can move the bill to that price and cycle. */
class LinkWithNewPriceTest {
    private val database = mockk<PennyWiseDatabase>()
    private val subscriptions = mockk<SubscriptionRepository>(relaxed = true)
    private val transactions = mockk<TransactionRepository>()
    private val useCase = MarkSubscriptionPaidUseCase(database, subscriptions, transactions, mockk())

    private val mar1 = LocalDate.of(2027, 3, 1)
    private val bill = SubscriptionEntity(
        id = 4, merchantName = "Synthetic Music", amount = BigDecimal("100"), currency = "EGP",
        nextPaymentDate = mar1, billingCycle = "Monthly",
    )

    private fun charge(currency: String = "EGP") = TransactionEntity(
        id = 9, amount = BigDecimal("1000"), merchantName = "Synthetic Music", category = "Entertainment",
        transactionType = TransactionType.EXPENSE, dateTime = mar1.atStartOfDay(), transactionHash = "h9", currency = currency,
    )

    @Before
    fun setUp() {
        mockkStatic("com.pennywiseai.tracker.data.database.RoomCompatKt")
        coEvery { database.withTransaction(any<suspend () -> Any?>()) } coAnswers {
            secondArg<suspend () -> Any?>().invoke()
        }
        every { subscriptions.advance(any(), any()) } answers { firstArg<LocalDate>().plusMonths(1) }
        coEvery { transactions.updateTransaction(any()) } just runs
        coEvery { subscriptions.activeExpenseSubscriptionsFor(any(), any()) } returns listOf(bill)
    }

    @After
    fun tearDown() = unmockkStatic("com.pennywiseai.tracker.data.database.RoomCompatKt")

    @Test
    fun `link and update bills the charge's amount every chosen cycle`() = runBlocking {
        val annual = bill.copy(amount = BigDecimal("1000"), billingCycle = "Annual", nextPaymentDate = mar1.plusYears(1))
        coEvery { subscriptions.getSubscriptionById(4) } returnsMany listOf(bill, annual)
        coEvery { transactions.getTransactionById(9) } returns charge()

        val result = useCase.linkWithNewPrice(4, 9, "Annual")

        coVerify { subscriptions.recordPriceChange(bill, BigDecimal("1000"), mar1, "Annual") }
        // Marked recurring, so no other bill's sheet offers it again.
        coVerify { transactions.updateTransaction(match { it.id == 9L && it.isRecurring }) }
        assertEquals(MarkSubscriptionPaidUseCase.Result.Linked(9, mar1.plusYears(1)), result)
    }

    @Test
    fun `an annual bill paid a week ago can still switch to a monthly plan from a later charge`() = runBlocking {
        val today = LocalDate.now()
        val yearly = bill.copy(billingCycle = "Annual", lastPaidAt = today.minusDays(7), nextPaymentDate = today.minusDays(7).plusYears(1))
        val later = charge().copy(dateTime = today.atStartOfDay())
        coEvery { subscriptions.getSubscriptionById(4) } returns yearly
        coEvery { transactions.getTransactionById(9) } returns later

        useCase.linkWithNewPrice(4, 9, "Monthly")

        coVerify { subscriptions.recordPriceChange(yearly, BigDecimal("1000"), today, "Monthly") }
    }

    @Test
    fun `a new price in a cycle already paid is not a second payment`() = runBlocking {
        val today = LocalDate.now()
        val paid = bill.copy(lastPaidAt = today.minusDays(2), nextPaymentDate = today.minusDays(2).plusMonths(1))
        coEvery { subscriptions.getSubscriptionById(4) } returns paid
        coEvery { transactions.getTransactionById(9) } returns charge().copy(dateTime = today.atStartOfDay())

        val refused = MarkSubscriptionPaidUseCase.Result.AlreadyMarked(paid.nextPaymentDate!!)
        assertEquals(refused, useCase.linkWithNewPrice(4, 9, null))
        // The bill's own cycle spelled out is no switch either.
        assertEquals(refused, useCase.linkWithNewPrice(4, 9, "monthly"))
        coVerify(exactly = 0) { subscriptions.recordPriceChange(any(), any(), any(), any()) }
        coVerify(exactly = 0) { transactions.updateTransaction(any()) }
    }

    @Test
    fun `a charge already paying a bill, deleted, or from before the last payment pays nothing`() = runBlocking {
        val paid = bill.copy(lastPaidAt = mar1)
        coEvery { subscriptions.getSubscriptionById(4) } returns paid
        for (stale in listOf(charge().copy(isRecurring = true), charge().copy(isDeleted = true), charge())) {
            coEvery { transactions.getTransactionById(9) } returns stale
            assertEquals(MarkSubscriptionPaidUseCase.Result.AlreadyMarked(mar1), useCase.linkWithNewPrice(4, 9, "Annual"))
            assertEquals(MarkSubscriptionPaidUseCase.Result.AlreadyMarked(mar1), useCase.linkExisting(4, 9))
        }
        coVerify(exactly = 0) { subscriptions.recordPriceChange(any(), any(), any(), any()) }
        coVerify(exactly = 0) { subscriptions.markPaid(any(), any(), any()) }
        coVerify(exactly = 0) { transactions.updateTransaction(any()) }
    }

    @Test
    fun `another bill's payment is not taken as this one's new price`() = runBlocking {
        val sibling = bill.copy(id = 5, amount = BigDecimal("1000"), bankName = "Manual Entry")
        coEvery { subscriptions.getSubscriptionById(4) } returns bill
        coEvery { subscriptions.activeExpenseSubscriptionsFor("Synthetic Music", "EGP") } returns listOf(bill, sibling)
        coEvery { transactions.getTransactionById(9) } returns charge()

        assertEquals(MarkSubscriptionPaidUseCase.Result.PaysAnotherBill, useCase.linkWithNewPrice(4, 9, null))
        coVerify(exactly = 0) { subscriptions.recordPriceChange(any(), any(), any(), any()) }
        coVerify(exactly = 0) { transactions.updateTransaction(any()) }
    }

    @Test
    fun `a charge in another currency is linked at the old price`() = runBlocking {
        coEvery { subscriptions.getSubscriptionById(4) } returns bill
        coEvery { transactions.getTransactionById(9) } returns charge(currency = "USD")

        useCase.linkWithNewPrice(4, 9, "Annual")

        coVerify(exactly = 0) { subscriptions.recordPriceChange(any(), any(), any(), any()) }
        coVerify { subscriptions.markPaid(4, mar1, mar1.plusMonths(1)) }
        coVerify { transactions.updateTransaction(match { it.id == 9L && it.isRecurring }) }
    }
}
