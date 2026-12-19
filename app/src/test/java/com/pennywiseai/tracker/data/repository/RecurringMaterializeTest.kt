package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.dao.RecurringTransactionDao
import com.pennywiseai.tracker.data.database.entity.RecurringFrequency
import com.pennywiseai.tracker.data.database.entity.RecurringTransactionEntity
import com.pennywiseai.tracker.data.database.withTransaction
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.time.LocalDate

private const val ROOM_COMPAT = "com.pennywiseai.tracker.data.database.RoomCompatKt"

/** materializeDue re-reads each template inside its transaction. */
class RecurringMaterializeTest {
    private val dao = mockk<RecurringTransactionDao>(relaxed = true)
    private val database = mockk<PennyWiseDatabase>()
    private val balances = mockk<AccountBalanceRepository>(relaxed = true)
    private val repo = RecurringTransactionRepository(dao, database, balances)

    @Before
    fun setUp() {
        mockkStatic(ROOM_COMPAT)
        coEvery { database.withTransaction(any<suspend () -> Any?>()) } coAnswers { secondArg<suspend () -> Any?>().invoke() }
    }

    @After
    fun tearDown() = unmockkStatic(ROOM_COMPAT)

    @Test
    fun `a template deleted after getDue creates nothing and moves no schedule`() = runBlocking {
        val today = LocalDate.of(2026, 5, 20)
        val template = RecurringTransactionEntity(
            id = 3, merchantName = "Rent", frequency = RecurringFrequency.WEEKLY, dayOfWeek = 1,
            nextDueDate = LocalDate.of(2026, 5, 4),
        )
        coEvery { dao.getDue(today) } returns listOf(template)
        coEvery { dao.getById(3) } returns null // deleted before the transaction ran

        val result = repo.materializeDue(today)

        assertEquals(RecurringTransactionRepository.MaterializeResult(created = 0, skippedCycles = 0), result)
        coVerify(exactly = 0) { balances.insertTransactionWithBalance(any(), any(), any(), any()) }
        coVerify(exactly = 0) { dao.updateNextDueDate(any(), any()) }
    }

    @Test
    fun `resuming a paused template moves its due date to the first occurrence on or after today`() {
        val today = LocalDate.of(2026, 12, 19)
        val rent = RecurringTransactionEntity(
            id = 4, merchantName = "Rent", frequency = RecurringFrequency.MONTHLY, dayOfMonth = 1,
            nextDueDate = LocalDate.of(2026, 3, 1), isActive = false,
        )

        assertEquals(LocalDate.of(2027, 1, 1), rent.nextDueOnOrAfter(today))
        assertEquals(today, rent.copy(dayOfMonth = 19, nextDueDate = LocalDate.of(2026, 3, 19)).nextDueOnOrAfter(today))
    }
}
