package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.dao.AccountBalanceDao
import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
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
import java.math.BigDecimal
import java.time.LocalDateTime

/**
 * A wallet added by hand that also gets SMS balances: a row entered by hand counts from
 * the balance the latest SMS stated, not from the opening figure. Before, 1000 opening,
 * an SMS stating 880, then a 10 expense showed 990.
 */
class ManualWalletSmsBalanceTest {
    private val created = LocalDateTime.of(2026, 1, 15, 12, 0)
    private var opening: AccountBalanceEntity? = null
    private var manual: AccountBalanceEntity? = null
    private val ledger = mutableListOf<TransactionEntity>()

    private val balanceDao = mockk<AccountBalanceDao>(relaxed = true) {
        coEvery { getOpeningRow(BANK, ACCT) } answers { opening }
        coEvery { getManualCurrentRow(BANK, ACCT) } answers { manual }
        coEvery { getLatestBalance(BANK, ACCT) } answers { manual }
        coEvery { getLatestBalanceByLast4(ACCT) } answers { manual }
        coEvery { countSmsSourcedBalances(BANK, ACCT) } returns 0
        coEvery { getEarliestBalanceTimestamp(BANK, ACCT) } returns created
        coEvery { updateBalanceById(any(), any()) } answers { opening = opening?.copy(balance = secondArg()) }
        coEvery { updateBalanceAndTimestampById(any(), any(), any()) } answers {
            manual = manual?.copy(balance = secondArg(), timestamp = thirdArg())
        }
    }
    private val transactionDao = mockk<TransactionDao>(relaxed = true) {
        coEvery { getTransactionsForAccountStrict(BANK, ACCT) } answers { ledger.toList() }
    }
    private val database = mockk<PennyWiseDatabase>()
    private val repo = AccountBalanceRepository(balanceDao, transactionDao, database, mockk(relaxed = true), kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))

    private fun balanceRow(source: String, balance: String, currency: String = "INR", credit: Boolean = false) = AccountBalanceEntity(
        id = if (source == AccountBalanceRepository.SOURCE_OPENING) 1 else 2,
        bankName = BANK, accountLast4 = ACCT, balance = BigDecimal(balance), timestamp = created,
        sourceType = source, currency = currency, isCreditCard = credit
    )

    private suspend fun spendByHand(id: Long, amount: String) {
        ledger += TransactionEntity(
            id = id, amount = BigDecimal(amount), merchantName = "Synthetic", category = "Others",
            transactionType = TransactionType.EXPENSE, dateTime = created, transactionHash = "h$id",
            bankName = BANK, accountNumber = ACCT, currency = "INR"
        )
        repo.recomputeManualBalance(BANK, ACCT)
    }

    private suspend fun smsStates(balance: String, at: LocalDateTime = LocalDateTime.now().plusMinutes(1), currency: String = "INR") =
        repo.anchorManualBalanceToSms(BANK, ACCT, BigDecimal(balance), currency, at)

    private fun assertBalance(expected: String) = assertEquals(0, BigDecimal(expected).compareTo(manual!!.balance))

    @Before
    fun setUp() {
        mockkStatic(ROOM_COMPAT)
        coEvery { database.withTransaction(any<suspend () -> Any?>()) } coAnswers {
            secondArg<suspend () -> Any?>().invoke()
        }
        opening = balanceRow(AccountBalanceRepository.SOURCE_OPENING, "1000")
        manual = balanceRow(AccountBalanceRepository.SOURCE_MANUAL, "1000")
    }

    @After
    fun tearDown() = unmockkStatic(ROOM_COMPAT)

    // #1805: the account was deleted and added again; its old entry is still there.
    @Test
    fun `an account added over existing entries shows the typed balance and counts them once`() = runBlocking {
        opening = null
        manual = null
        coEvery { balanceDao.insertBalance(any()) } answers {
            val row = firstArg<AccountBalanceEntity>()
            if (row.sourceType == AccountBalanceRepository.SOURCE_OPENING) opening = row.copy(id = 1) else manual = row.copy(id = 2)
            1L
        }
        ledger += TransactionEntity(
            id = 1, amount = BigDecimal("1000"), merchantName = "Synthetic", category = "Others",
            transactionType = TransactionType.EXPENSE, dateTime = created, transactionHash = "h1",
            bankName = BANK, accountNumber = ACCT, currency = "INR"
        )

        repo.seedManualAccount(balanceRow(AccountBalanceRepository.SOURCE_MANUAL, "4000"), BigDecimal("4000"))
        assertBalance("4000")

        spendByHand(2, "100")
        assertBalance("3900")
    }

    @Test
    fun `a spend entered by hand comes off the balance the SMS stated`() = runBlocking {
        smsStates("880")
        assertBalance("880")

        spendByHand(1, "10")
        assertBalance("870")

        smsStates("820")
        assertBalance("820")

        spendByHand(2, "5")
        assertBalance("815")
    }

    @Test
    fun `a hand-kept wallet rejects an SMS balance in another currency, and accepts its own`() = runBlocking {
        assertEquals(true, repo.manualAccountRejectsSmsBalance(BANK, ACCT, "SAR"))
        assertEquals(false, repo.manualAccountRejectsSmsBalance(BANK, ACCT, "inr"))
    }

    @Test
    fun `a scan that reads two past messages ends on the newer one, in either order`() = runBlocking {
        smsStates("880", at = created.plusDays(1))
        smsStates("820", at = created.plusDays(2))
        assertBalance("820")

        setUp()
        smsStates("820", at = created.plusDays(2))
        smsStates("880", at = created.plusDays(1))
        assertBalance("820")
    }

    @Test
    fun `an SMS older than the balance kept by hand changes nothing`() = runBlocking {
        smsStates("880", at = created.minusDays(3))

        assertBalance("1000")
    }

    @Test
    fun `a wallet known only from SMS gets no opening or manual row`() = runBlocking {
        opening = null
        manual = null

        smsStates("880")

        coVerify(exactly = 0) { balanceDao.insertBalance(any()) }
        coVerify(exactly = 0) { balanceDao.updateBalanceAndTimestampById(any(), any(), any()) }
    }

    @Test
    fun `a balance in another currency changes nothing`() = runBlocking {
        smsStates("880", currency = "USD")

        assertBalance("1000")
    }

    @Test
    fun `a card is left alone`() = runBlocking {
        opening = balanceRow(AccountBalanceRepository.SOURCE_OPENING, "1000", credit = true)

        smsStates("880")

        assertBalance("1000")
    }

    private companion object {
        const val BANK = "Test Wallet"
        const val ACCT = "WALLET"
        const val ROOM_COMPAT = "com.pennywiseai.tracker.data.database.RoomCompatKt"
    }
}
