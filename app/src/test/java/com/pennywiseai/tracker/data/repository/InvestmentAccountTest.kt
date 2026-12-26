package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.dao.AccountBalanceDao
import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.domain.model.AccountType
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

/** An investment account's value, what was put in, and the gain between them (#1799). */
class InvestmentAccountTest {
    private val time = LocalDateTime.of(2026, 12, 1, 12, 0)
    private var nextId = 1L
    private val rows = mutableListOf<AccountBalanceEntity>()
    private val ledger = mutableListOf<TransactionEntity>()

    private val latest get() = rows.maxByOrNull { it.timestamp }

    private val balanceDao = mockk<AccountBalanceDao>(relaxed = true) {
        coEvery { getOpeningRow(FUND, ID) } answers { rows.firstOrNull { it.sourceType == AccountBalanceRepository.SOURCE_OPENING } }
        coEvery { getManualCurrentRow(FUND, ID) } answers { rows.firstOrNull { it.sourceType == AccountBalanceRepository.SOURCE_MANUAL } }
        coEvery { getLatestBalance(FUND, ID) } answers { latest }
        coEvery { countSmsSourcedBalances(FUND, ID) } returns 0
        coEvery { getEarliestBalanceTimestamp(FUND, ID) } answers { rows.minOf { it.timestamp } }
        coEvery { insertBalance(any()) } answers {
            val row = firstArg<AccountBalanceEntity>().copy(id = nextId++)
            rows += row
            row.id
        }
        coEvery { updateBalanceById(any(), any()) } answers {
            rows.replaceAll { if (it.id == firstArg<Long>()) it.copy(balance = secondArg()) else it }
        }
        coEvery { updateBalanceAndTimestampById(any(), any(), any()) } answers {
            rows.replaceAll { if (it.id == firstArg<Long>()) it.copy(balance = secondArg(), timestamp = thirdArg()) else it }
        }
        coEvery { setInvestedBase(FUND, ID, any()) } answers {
            rows.replaceAll { it.copy(investedBase = thirdArg()) }
            rows.size
        }
        coEvery { updateAccountType(FUND, ID, any(), any()) } answers {
            rows.replaceAll { it.copy(accountType = thirdArg()) }
            rows.size
        }
        coEvery { updateAccountCurrency(FUND, ID, any()) } answers {
            rows.replaceAll { it.copy(currency = thirdArg()) }
            rows.size
        }
    }
    private val transactionDao = mockk<TransactionDao>(relaxed = true) {
        coEvery { getTransactionsForAccountStrict(FUND, ID) } answers { ledger.filter { it.bankName == FUND } }
        coEvery { getTransfersForAccount(ID) } answers { ledger.filter { it.transactionType == TransactionType.TRANSFER } }
    }
    private val database = mockk<PennyWiseDatabase>()
    private val repo = AccountBalanceRepository(
        balanceDao, transactionDao, database, mockk(relaxed = true), CoroutineScope(Dispatchers.Unconfined)
    )

    private fun template(type: String = "INVESTMENT") = AccountBalanceEntity(
        bankName = FUND, accountLast4 = ID, balance = BigDecimal.ZERO, timestamp = time, accountType = type, currency = "INR"
    )

    private fun moved(amount: String, into: Boolean, currency: String = "INR") = TransactionEntity(
        id = nextId++, amount = BigDecimal(amount), merchantName = "Synthetic", category = "Investment",
        transactionType = TransactionType.TRANSFER, dateTime = time, transactionHash = "h$nextId", currency = currency,
        bankName = BANK, accountNumber = "0001",
        fromBankName = if (into) BANK else FUND, fromAccount = if (into) "0001" else ID,
        toBankName = if (into) FUND else BANK, toAccount = if (into) ID else "0001"
    )

    private suspend fun add(row: TransactionEntity) {
        ledger += row
        repo.recomputeManualBalance(FUND, ID)
    }

    private suspend fun assertFigures(value: String, invested: String) {
        assertEquals(0, BigDecimal(value).compareTo(latest!!.balance))
        assertEquals(0, BigDecimal(invested).compareTo(repo.investedIn(latest!!)))
    }

    @Before
    fun setUp() {
        mockkStatic(ROOM_COMPAT)
        coEvery { database.withTransaction(any<suspend () -> Any?>()) } coAnswers { secondArg<suspend () -> Any?>().invoke() }
    }

    @After
    fun tearDown() = unmockkStatic(ROOM_COMPAT)

    @Test
    fun `a SIP and a redemption move both figures, a value update only the gain`() = runBlocking {
        repo.seedManualAccount(template(), BigDecimal("60000"), invested = BigDecimal("50000"))
        assertFigures("60000", "50000")

        add(moved("5000", into = true))
        assertFigures("65000", "55000")

        repo.updateInvestment(FUND, ID, BigDecimal("70000"), invested = null)
        assertFigures("70000", "55000")
        repo.updateInvestment(FUND, ID, BigDecimal("72000"), invested = null)
        assertFigures("72000", "55000")

        add(moved("10000", into = false))
        assertFigures("62000", "45000")
    }

    @Test
    fun `transfers already there when the account is added are part of what was typed`() = runBlocking {
        ledger += moved("5000", into = true)
        repo.seedManualAccount(template(), BigDecimal("60000"), invested = BigDecimal("50000"))
        assertFigures("60000", "50000")
    }

    @Test
    fun `correcting what was invested keeps the value, and the next SIP adds to it`() = runBlocking {
        repo.seedManualAccount(template(), BigDecimal("60000"), invested = BigDecimal("60000"))
        add(moved("5000", into = true))
        repo.updateInvestment(FUND, ID, BigDecimal("65000"), invested = BigDecimal("48000"))
        assertFigures("65000", "48000")
        add(moved("5000", into = true))
        assertFigures("70000", "53000")
    }

    @Test
    fun `a dividend or a charge on the account is gain, not money put in`() = runBlocking {
        repo.seedManualAccount(template(), BigDecimal("1000"), invested = BigDecimal("1000"))
        add(moved("50", into = true).copy(
            transactionType = TransactionType.INCOME, bankName = FUND, accountNumber = ID,
            fromBankName = null, fromAccount = null, toBankName = null, toAccount = null
        ))
        assertFigures("1050", "1000")
    }

    @Test
    fun `a transfer in another currency moves neither figure`() = runBlocking {
        repo.seedManualAccount(template(), BigDecimal("1000"), invested = BigDecimal("900"))
        add(moved("10", into = true, currency = "USD"))
        assertFigures("1000", "900")
    }

    @Test
    fun `a wallet turned into an investment starts with no gain`() = runBlocking {
        repo.seedManualAccount(template("WALLET"), BigDecimal("3000"))
        repo.setAccountType(FUND, ID, AccountType.INVESTMENT)
        assertFigures("3000", "3000")
    }

    @Test
    fun `changing the account's currency doesn't set the old one's money against the new value`() = runBlocking {
        repo.seedManualAccount(template(), BigDecimal("60000"), invested = BigDecimal("50000"))
        repo.updateManualBalanceAndCurrency(FUND, ID, "USD", BigDecimal("700"))
        assertFigures("700", "700")
    }

    private companion object {
        const val FUND = "Example Fund"
        const val ID = "WALLET"
        const val BANK = "Test Bank"
        const val ROOM_COMPAT = "com.pennywiseai.tracker.data.database.RoomCompatKt"
    }
}
