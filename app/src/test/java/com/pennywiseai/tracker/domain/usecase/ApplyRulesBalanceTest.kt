package com.pennywiseai.tracker.domain.usecase

import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.domain.model.rule.ActionType
import com.pennywiseai.tracker.domain.model.rule.FieldModification
import com.pennywiseai.tracker.domain.model.rule.RuleApplication
import com.pennywiseai.tracker.domain.model.rule.TransactionField
import com.pennywiseai.tracker.domain.repository.RuleRepository
import com.pennywiseai.tracker.domain.service.RuleEngine
import io.mockk.coEvery
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

private const val ROOM_COMPAT = "com.pennywiseai.tracker.data.database.RoomCompatKt"

/** A rule moving a past transfer's leg moves the balances too, as a manual edit does (#1068). */
class ApplyRulesBalanceTest {
    private val transactions = mockk<TransactionRepository>(relaxed = true)
    private val engine = mockk<RuleEngine>()
    private val tags = mockk<TagRepository>(relaxed = true)
    private val balances = mockk<AccountBalanceRepository>(relaxed = true)
    private val database = mockk<PennyWiseDatabase>()
    private val useCase = ApplyRulesToPastTransactionsUseCase(
        transactions,
        mockk<RuleRepository>(relaxed = true),
        engine,
        tags,
        balances,
        database
    )

    @Before
    fun setUp() {
        mockkStatic(ROOM_COMPAT)
        coEvery { database.withTransaction(any<suspend () -> Any?>()) } coAnswers {
            secondArg<suspend () -> Any?>().invoke()
        }
    }

    @After
    fun tearDown() = unmockkStatic(ROOM_COMPAT)

    @Test
    fun ruleChangingTransferLegShiftsBalances() = runBlocking {
        val original = TransactionEntity(
            id = 1,
            amount = BigDecimal("500"),
            merchantName = "Move",
            category = "Transfer",
            transactionType = TransactionType.TRANSFER,
            dateTime = LocalDateTime.of(2026, 10, 1, 10, 0),
            transactionHash = "h",
            fromBankName = "Cash",
            fromAccount = "",
            toBankName = "Wallet A",
            toAccount = ""
        )
        val updated = original.copy(toBankName = "Wallet B")
        val application = RuleApplication(
            ruleId = "r",
            ruleName = "To B",
            transactionId = "1",
            fieldsModified = listOf(
                FieldModification(TransactionField.TRANSFER_TO_ACCOUNT, "Wallet A||", "Wallet B||", ActionType.SET)
            )
        )
        coEvery { transactions.countLiveTransactions() } returns 1
        coEvery { transactions.maxLiveTransactionId() } returns 1L
        coEvery { transactions.getTransactionsPageAfter(any(), any(), any()) } answers {
            if (firstArg<Long>() < 1) listOf(original) else emptyList()
        }
        every { engine.shouldBlockTransaction(any(), any(), any()) } returns null
        every { engine.evaluateRules(any(), any(), any()) } returns (updated to listOf(application))

        val result = useCase.applyAllActiveRulesToTransactions()

        assertEquals(1, result.totalUpdated)
        coVerifyOrder {
            database.withTransaction(any<suspend () -> Any?>())
            balances.pinManualOpenings(original, updated)
            transactions.updateTransaction(updated)
            balances.reflectTransactionEdit(original, updated)
        }
    }

    @Test
    fun ruleMovingRowToAnotherAccountDropsItsSmsBalance() = runBlocking {
        val original = TransactionEntity(
            id = 1,
            amount = BigDecimal("255.55"),
            merchantName = "Juicebar Test",
            category = "Food & Dining",
            transactionType = TransactionType.EXPENSE,
            dateTime = LocalDateTime.of(2026, 10, 1, 10, 0),
            transactionHash = "h",
            bankName = "Bank A",
            accountNumber = "1234",
            balanceAfter = BigDecimal("50332.05")
        )
        val ruleResult = original.copy(bankName = "Bank B", accountNumber = "9034")
        val application = RuleApplication(
            ruleId = "r",
            ruleName = "To B",
            transactionId = "1",
            fieldsModified = listOf(
                FieldModification(TransactionField.ACCOUNT, "Bank A||1234", "Bank B||9034", ActionType.SET)
            )
        )
        coEvery { transactions.countLiveTransactions() } returns 1
        coEvery { transactions.maxLiveTransactionId() } returns 1L
        coEvery { transactions.getTransactionsPageAfter(any(), any(), any()) } answers {
            if (firstArg<Long>() < 1) listOf(original) else emptyList()
        }
        every { engine.shouldBlockTransaction(any(), any(), any()) } returns null
        every { engine.evaluateRules(any(), any(), any()) } returns (ruleResult to listOf(application))

        val result = useCase.applyAllActiveRulesToTransactions()

        assertEquals(1, result.totalUpdated)
        // The 50332.05 was Bank A's balance; on Bank B it would read as that account's.
        val moved = ruleResult.copy(balanceAfter = null)
        coVerifyOrder {
            transactions.updateTransaction(moved)
            balances.reflectTransactionEdit(original, moved)
        }
    }
}
