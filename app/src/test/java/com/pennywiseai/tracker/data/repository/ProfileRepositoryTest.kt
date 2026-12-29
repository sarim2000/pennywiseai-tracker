package com.pennywiseai.tracker.data.repository

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.BudgetEntity
import com.pennywiseai.tracker.data.database.entity.BudgetPeriodType
import com.pennywiseai.tracker.data.database.entity.CardEntity
import com.pennywiseai.tracker.data.database.entity.CardType
import com.pennywiseai.tracker.data.database.entity.GoalEntity
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.RecurringTransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

/** Adding, editing and deleting profiles, on a real Room database (in-memory, bundled SQLite). */
class ProfileRepositoryTest {
    private val db = Room.inMemoryDatabaseBuilder(
        mockk<Context>(relaxed = true).also { every { it.applicationContext } returns it },
        PennyWiseDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).build()
    private val repo = ProfileRepository(db, db.profileDao())
    private val at = LocalDateTime.of(2026, 12, 1, 9, 0)

    @Before
    fun seed() = runBlocking<Unit> {
        db.profileDao().insertAll(listOf(ProfileEntity(1, "Personal", "#000000"), ProfileEntity(2, "Business", "#000000", 1)))
        listOf("0001", "0002").forEach {
            db.accountBalanceDao().insertBalance(
                AccountBalanceEntity(bankName = BANK, accountLast4 = it, balance = BigDecimal.TEN, timestamp = at)
            )
        }
        db.cardDao().insertCard(CardEntity(cardLast4 = "1111", cardType = CardType.DEBIT, bankName = BANK, accountLast4 = "0001"))
    }

    @After
    fun close() = db.close()

    private suspend fun row(account: String, profile: Long?, deleted: Boolean = false) = db.transactionDao().insertTransaction(
        TransactionEntity(
            amount = BigDecimal.TEN, merchantName = "Shop", category = "Food", transactionType = TransactionType.EXPENSE,
            dateTime = at, currency = "INR", transactionHash = "$account-$profile-$deleted", bankName = BANK,
            accountNumber = account, profileId = profile, isDeleted = deleted
        )
    )

    private suspend fun add(vararg accounts: String, moveRows: Boolean = false) =
        repo.save(null, "Father", "#FB8C00", accounts.map { BANK to it }, emptyList(), moveRows)

    private suspend fun profileOf(account: String) = db.accountBalanceDao().getLatestBalance(BANK, account)?.profileId
    private suspend fun profileOfRow(id: Long) = db.transactionDao().getTransactionById(id)?.profileId

    @Test
    fun `a new profile takes the accounts picked for it and comes last`() = runBlocking {
        val father = add("0001")
        assertEquals(listOf("Personal", "Business", "Father"), db.profileDao().getAllProfiles().map { it.name })
        assertEquals(father, profileOf("0001"))
        assertEquals(1L, profileOf("0002"))
        val stored = db.profileDao().getById(father)!!
        repo.save(stored, "Dad", "#FB8C00", listOf(BANK to "0002"), listOf(BANK to "0001"), false)
        assertEquals("Dad", db.profileDao().getById(father)?.name)
        assertEquals(1L, profileOf("0001"))
        assertEquals(father, profileOf("0002"))
    }

    @Test
    fun `rows set to another profile move with their account, its linked card's too, only when asked`() = runBlocking {
        val own = row("0001", 2)
        val onCard = row("1111", 2)
        val other = row("0002", 2)
        assertEquals(2, repo.countRowsSetElsewhere(null, listOf(BANK to "0001"), emptyList()))
        val father = add("0001")
        assertEquals(2L, profileOfRow(onCard))
        repo.save(db.profileDao().getById(father), "Father", "#FB8C00", listOf(BANK to "0001"), emptyList(), true)
        assertEquals(listOf(father, father, 2L), listOf(own, onCard, other).map { profileOfRow(it) })
    }

    @Test
    fun `an account of its own with a linked card's digits keeps its rows`() = runBlocking {
        db.accountBalanceDao().insertBalance(
            AccountBalanceEntity(bankName = BANK, accountLast4 = "1111", balance = BigDecimal.TEN, timestamp = at, sourceType = "MANUAL")
        )
        val row = row("1111", 2)
        assertEquals(0, repo.countRowsSetElsewhere(null, listOf(BANK to "0001"), emptyList()))
        add("0001", moveRows = true)
        assertEquals(2L, profileOfRow(row))
    }

    @Test
    fun `deleting a profile keeps everything it held`() = runBlocking<Unit> {
        val father = add("0001")
        val row = row("0002", father)
        val trashed = row("0002", father, deleted = true)
        db.goalDao().insertGoal(GoalEntity(uid = "g", name = "Trip", targetAmount = BigDecimal.TEN, profileId = father))
        val rent = db.recurringTransactionDao().insert(RecurringTransactionEntity(merchantName = "Rent", profileId = father))
        repo.delete(father)
        assertNull(db.profileDao().getById(father))
        assertEquals(1L, profileOf("0001"))
        assertNull(profileOfRow(row))
        assertNull(profileOfRow(trashed))
        assertNull(db.goalDao().getAllGoals().single().profileId)
        assertEquals(1L, db.recurringTransactionDao().getById(rent)?.profileId)
    }

    @Test
    fun `a new profile never takes a deleted one's budget`() = runBlocking {
        val father = add()
        db.budgetDao().insertBudget(
            BudgetEntity(
                name = "Medicine", limitAmount = BigDecimal.TEN, periodType = BudgetPeriodType.MONTHLY,
                startDate = LocalDate.of(2026, 12, 1), endDate = LocalDate.of(2026, 12, 31), scopeProfileId = father
            )
        )
        assertEquals(1, repo.countBudgets(father))
        repo.delete(father)
        assertEquals(father + 1, add())
    }

    @Test
    fun `Personal and Business can't be deleted`() = runBlocking {
        repo.delete(1)
        repo.delete(2)
        assertEquals(2, db.profileDao().getAllProfiles().size)
    }

    private companion object {
        const val BANK = "Test Bank"
    }
}
