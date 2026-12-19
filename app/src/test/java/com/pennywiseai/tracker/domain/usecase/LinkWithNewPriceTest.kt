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
import io.mockk.mockk
import io.mockk.mockkStatic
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
        assertEquals(MarkSubscriptionPaidUseCase.Result.Linked(9, mar1.plusYears(1)), result)
    }

    @Test
    fun `a charge in another currency is linked at the old price`() = runBlocking {
        coEvery { subscriptions.getSubscriptionById(4) } returns bill
        coEvery { transactions.getTransactionById(9) } returns charge(currency = "USD")

        useCase.linkWithNewPrice(4, 9, "Annual")

        coVerify(exactly = 0) { subscriptions.recordPriceChange(any(), any(), any(), any()) }
        coVerify { subscriptions.markPaid(4, mar1, mar1.plusMonths(1)) }
    }
}
