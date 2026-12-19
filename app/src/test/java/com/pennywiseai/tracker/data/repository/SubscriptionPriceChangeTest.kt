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
    fun `confirming it bills the new price and moves past the charge's cycle`() = runBlocking {
        val feb10 = LocalDate.of(2027, 2, 10)

        repository.recordPriceChange(subscription, BigDecimal("300"), feb10)

        coVerify { dao.updateSubscription(match { it.id == 3L && it.amount == BigDecimal("300") }) }
        coVerify { dao.markPaid(3, feb10, LocalDate.of(2027, 3, 10), 0, SubscriptionState.ACTIVE) }
    }
}
