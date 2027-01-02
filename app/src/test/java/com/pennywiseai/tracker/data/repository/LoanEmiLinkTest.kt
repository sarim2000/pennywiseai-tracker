package com.pennywiseai.tracker.data.repository

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.SubscriptionDirection
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionState
import com.pennywiseai.tracker.presentation.accounts.LoanEmi
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

/** The bill linked to a loan account as its EMI (#2027), on a real Room database. */
class LoanEmiLinkTest {
    private val db = Room.inMemoryDatabaseBuilder(
        mockk<Context>(relaxed = true).also { every { it.applicationContext } returns it },
        PennyWiseDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).build()
    private val dao = db.subscriptionDao()

    @After
    fun close() = db.close()

    private fun bill(name: String, total: Int? = 12) = SubscriptionEntity(
        merchantName = name, amount = BigDecimal("1500"), nextPaymentDate = LocalDate.of(2027, 1, 5), totalPayments = total
    )

    private suspend fun links() = dao.getAllSubscriptions().first().associate { it.merchantName to it.loanAccount }

    @Test
    fun `a loan has one EMI, and linking or clearing it leaves other loans alone`() = runBlocking {
        val home = dao.insertSubscription(bill("Home"))
        val car = dao.insertSubscription(bill("Car"))
        val bike = dao.insertSubscription(bill("Bike"))
        dao.linkToLoan("Bank_1111", home)
        dao.linkToLoan("Bank_2222", car)

        dao.linkToLoan("Bank_1111", bike)
        assertEquals(mapOf("Home" to null, "Car" to "Bank_2222", "Bike" to "Bank_1111"), links())

        dao.linkToLoan("Bank_1111", null)
        assertEquals(mapOf("Home" to null, "Car" to "Bank_2222", "Bike" to null), links())
    }

    @Test
    fun `the link follows a renamed or merged loan, and goes when it's deleted`() = runBlocking {
        dao.linkToLoan("Bank_1111", dao.insertSubscription(bill("Home")))
        dao.linkToLoan("Bank_2222", dao.insertSubscription(bill("Car")))

        db.moveScopedBudgets("Bank", "1111", to = "New Bank" to "1111")
        assertEquals(mapOf("Home" to "New Bank_1111", "Car" to "Bank_2222"), links())
        db.moveScopedBudgets("Bank", "2222", to = null)
        assertEquals(mapOf("Home" to "New Bank_1111", "Car" to null), links())
        db.moveScopedBudgets("New Bank", "1111", to = "Bank" to "3333", merged = true)
        assertEquals(mapOf("Home" to "Bank_3333", "Car" to null), links())
    }

    @Test
    fun `the loan shows its own EMI, a paid-off one too, and offers active expenses with plans first`() {
        val emi = bill("EMI").copy(id = 1, loanAccount = "Bank_1111", state = SubscriptionState.ENDED, paymentsMade = 12)
        val foreclosed = bill("Foreclosed").copy(id = 6, loanAccount = "Bank_1111", state = SubscriptionState.ENDED, paymentsMade = 8)
        val gym = bill("Gym", total = null).copy(id = 2)
        val other = bill("Other").copy(id = 3, loanAccount = "Bank_2222")
        val hidden = bill("Hidden").copy(id = 4, loanAccount = "Bank_1111", state = SubscriptionState.HIDDEN)
        val salary = bill("Salary", total = null).copy(id = 5, direction = SubscriptionDirection.INCOME)

        val row = LoanEmi.of(listOf(emi, foreclosed, gym, other, hidden, salary), "Bank_1111")

        assertEquals(listOf("EMI"), row.linked.map { it.merchantName })
        assertEquals(listOf("Other", "Gym"), row.canLink.map { it.merchantName })
    }
}
