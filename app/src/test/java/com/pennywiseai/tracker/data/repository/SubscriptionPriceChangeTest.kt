package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.dao.SubscriptionDao
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionState
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

/** A new price the user didn't confirm on its first charge is still offered on the next ones. */
class SubscriptionPriceChangeTest {
    private val dao = mockk<SubscriptionDao>(relaxed = true)
    private val repository = SubscriptionRepository(dao, mockk())

    // Billed 240 on the 10th; the Jan 10 charge came at 300 and its alert went unanswered.
    private val subscription = SubscriptionEntity(
        id = 3, merchantName = "Synthetic Stream", amount = BigDecimal("240"), currency = "EGP",
        nextPaymentDate = LocalDate.of(2027, 1, 10), billingCycle = "Monthly",
    ).also {
        coEvery { dao.getSubscriptionsByStateList(SubscriptionState.ACTIVE) } returns listOf(it)
        coEvery { dao.getSubscriptionById(3) } returns it
    }

    private fun charge(on: LocalDate, amount: String = "300") = TransactionEntity(
        amount = BigDecimal(amount), merchantName = "SYNTHETIC STREAM", category = "Entertainment",
        transactionType = TransactionType.EXPENSE, dateTime = on.atStartOfDay(), transactionHash = "h$on",
        currency = "EGP",
    )

    @Test
    fun `the next cycle's charge at the new price is still offered`() = runBlocking {
        assertEquals(subscription, repository.priceChangedSubscriptionFor(charge(LocalDate.of(2027, 2, 10))))
        assertEquals(subscription, repository.priceChangedSubscriptionFor(charge(LocalDate.of(2027, 4, 13))))
    }

    @Test
    fun `a mid-cycle charge at another amount is not a new price`() = runBlocking {
        assertNull(repository.priceChangedSubscriptionFor(charge(LocalDate.of(2027, 2, 24))))
    }

    @Test
    fun `a charge at another bill's price is not offered`() = runBlocking {
        val sibling = subscription.copy(id = 4, amount = BigDecimal("300"))
        coEvery { dao.getSubscriptionsByStateList(SubscriptionState.ACTIVE) } returns listOf(subscription, sibling)
        assertNull(repository.priceChangedSubscriptionFor(charge(LocalDate.of(2027, 2, 10))))
    }

    @Test
    fun `confirming it bills the new price and moves past the charge's cycle`() = runBlocking {
        val feb10 = LocalDate.of(2027, 2, 10)

        repository.recordPriceChange(subscription, BigDecimal("300"), feb10)

        coVerify { dao.updateSubscription(match { it.id == 3L && it.amount == BigDecimal("300") }) }
        coVerify { dao.markPaid(3, feb10, LocalDate.of(2027, 3, 10), 0, SubscriptionState.ACTIVE) }
    }

    @Test
    fun `a plan switch takes the new cycle, and the next payment is that cycle on`() = runBlocking {
        // Dates from today: the next payment is caught up to it.
        val charged = LocalDate.now().minusDays(3)
        val annual = subscription.copy(amount = BigDecimal("1000"), billingCycle = "Annual")
        coEvery { dao.getSubscriptionById(3) } returnsMany listOf(subscription, annual)

        repository.recordPriceChange(subscription, BigDecimal("1000"), charged, billingCycle = "Annual")

        coVerify { dao.updateSubscription(match { it.amount == BigDecimal("1000") && it.billingCycle == "Annual" }) }
        coVerify { dao.markPaid(3, charged, charged.plusYears(1), 0, SubscriptionState.ACTIVE) }
    }

    @Test
    fun `a switch to a shorter cycle from an older charge starts from today, not in the past`() = runBlocking {
        val today = LocalDate.now()
        val fourWeeksAgo = today.minusDays(28)
        coEvery { dao.getSubscriptionById(3) } returnsMany listOf(subscription, subscription.copy(billingCycle = "Weekly"))

        repository.recordPriceChange(subscription, BigDecimal("60"), fourWeeksAgo, billingCycle = "Weekly")

        // Weekly from four weeks ago: due today, not three weeks overdue.
        coVerify { dao.markPaid(3, fourWeeksAgo, today, 0, SubscriptionState.ACTIVE) }
    }

    @Test
    fun `a plan switch starts a new count and share, a new price alone keeps them`() = runBlocking {
        val charged = LocalDate.now().minusDays(3)
        var saved = subscription.copy(
            amount = BigDecimal("130"), nextPaymentDate = charged, totalPayments = 12, paymentsMade = 10, myShareAmount = BigDecimal("65"),
        )
        coEvery { dao.getSubscriptionById(3) } answers { saved }
        coEvery { dao.updateSubscription(any()) } answers { saved = firstArg() }

        // The bill's own cycle spelled out is no switch.
        repository.recordPriceChange(saved, BigDecimal("160"), charged, billingCycle = "monthly")
        assertEquals(listOf(12, BigDecimal("65")), listOf(saved.totalPayments, saved.myShareAmount))
        coVerify { dao.markPaid(3, charged, charged.plusMonths(1), 11, SubscriptionState.ACTIVE) }

        saved = saved.copy(amount = BigDecimal("130"), paymentsMade = 11)
        repository.recordPriceChange(saved, BigDecimal("1300"), charged, billingCycle = "Annual")
        assertNull(saved.totalPayments)
        assertEquals(BigDecimal("650.00"), saved.myShareAmount)
        // Not the old plan's 12th payment, which would have ended it.
        coVerify { dao.markPaid(3, charged, charged.plusYears(1), 0, SubscriptionState.ACTIVE) }
    }

    @Test
    fun `a switch to a shorter cycle pulls the next payment in`() = runBlocking {
        val charged = LocalDate.now().minusDays(3)
        val yearly = subscription.copy(billingCycle = "Annual", nextPaymentDate = charged.plusYears(1))
        coEvery { dao.getSubscriptionById(3) } returnsMany listOf(yearly, yearly.copy(billingCycle = "Monthly"))

        repository.recordPriceChange(yearly, BigDecimal("100"), charged, billingCycle = "Monthly")

        coVerify { dao.markPaid(3, charged, charged.plusMonths(1), 0, SubscriptionState.ACTIVE) }
    }
}
