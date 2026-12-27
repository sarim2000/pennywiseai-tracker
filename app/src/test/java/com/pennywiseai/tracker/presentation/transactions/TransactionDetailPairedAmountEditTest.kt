package com.pennywiseai.tracker.presentation.transactions

import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.dao.AccountBalanceDao
import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.widget.WidgetRefresher
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

/**
 * #1531: editing the amount of one leg of a marked transfer pair carries to the other leg
 * when the two held the same amount in the same currency, so both accounts move.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TransactionDetailPairedAmountEditTest {
    private val time = LocalDateTime.of(2026, 1, 1, 12, 0)
    private var rows = mutableListOf<TransactionEntity>()
    private val latest = mutableMapOf<String, AccountBalanceEntity>()
    private val opening = mutableMapOf<String, AccountBalanceEntity>()

    private fun row(id: Long, account: String, amount: String, currency: String = "INR") = TransactionEntity(
        id = id, amount = BigDecimal(amount), currency = currency, merchantName = "Synthetic", category = "Others",
        transactionType = TransactionType.TRANSFER, dateTime = time, transactionHash = "h$id",
        bankName = bank(account), accountNumber = account,
        fromAccount = SOURCE, toAccount = DESTINATION, fromBankName = bank(SOURCE), toBankName = bank(DESTINATION),
        transferPairId = "pair"
    )

    private fun bank(account: String) = "Bank $account"
    private fun stored(id: Long) = rows.first { it.id == id }
    private fun balance(account: String) = latest.getValue(account).balance

    private fun assertBalance(account: String, expected: String) =
        assertEquals("balance of $account", 0, BigDecimal(expected).compareTo(balance(account)))

    private fun assertAmounts(source: String, destination: String) {
        assertEquals(0, BigDecimal(source).compareTo(stored(1).amount))
        assertEquals(0, BigDecimal(destination).compareTo(stored(2).amount))
    }

    private val balanceDao = mockk<AccountBalanceDao>(relaxed = true) {
        every { getAllLatestBalances() } returns flowOf(emptyList())
        coEvery { getOpeningRow(any(), any()) } answers { opening[secondArg()] }
        coEvery { getLatestBalance(any(), any()) } answers { latest[secondArg()] }
        coEvery { countSmsSourcedBalances(any(), any()) } returns 0
        coEvery { getEarliestBalanceTimestamp(any(), any()) } returns time
        coEvery { getManualCurrentRow(any(), any()) } answers {
            latest[secondArg()]?.takeIf { it.sourceType == AccountBalanceRepository.SOURCE_MANUAL }
        }
        coEvery { insertBalance(any()) } answers {
            val row = firstArg<AccountBalanceEntity>()
            if (row.sourceType == AccountBalanceRepository.SOURCE_OPENING) {
                opening[row.accountLast4] = row
            } else {
                latest[row.accountLast4] = row.copy(id = row.accountLast4.toLong())
            }
            1L
        }
        // The row each leg's transaction wrote: an edit moves it in place.
        coEvery { getOwnBalanceRow(any(), any(), any()) } answers {
            latest[secondArg()]?.takeIf { it.transactionId == thirdArg<Long>() }
        }
        coEvery { getOwnBalanceRowViaDebitCard(any(), any(), any()) } returns null // no cards here
        coEvery { updateBalanceById(any(), any()) } answers {
            val entry = latest.entries.first { it.value.id == firstArg<Long>() }
            latest[entry.key] = entry.value.copy(balance = secondArg())
        }
        coEvery { updateBalanceAndTimestampById(any(), any(), any()) } answers {
            val entry = latest.entries.first { it.value.id == firstArg<Long>() }
            latest[entry.key] = entry.value.copy(balance = secondArg())
            1
        }
    }
    private val transactionDao = mockk<TransactionDao>(relaxed = true) {
        coEvery { getTransfersForAccount(any()) } answers {
            rows.filter { !it.isDeleted && (it.fromAccount == firstArg<String>() || it.toAccount == firstArg<String>()) }
        }
        coEvery { getTransactionsForAccountStrict(any(), any()) } returns emptyList()
    }
    private val database = mockk<PennyWiseDatabase> {
        every { cardDao() } returns mockk { every { getAllCards() } returns flowOf(emptyList()) }
    }
    private val balances = AccountBalanceRepository(
        balanceDao, transactionDao, database, mockk(relaxed = true),
        kotlinx.coroutines.CoroutineScope(Dispatchers.Unconfined)
    )
    private val transactions = mockk<TransactionRepository>(relaxed = true) {
        coEvery { getTransactionById(any()) } answers { rows.firstOrNull { it.id == firstArg<Long>() } }
        coEvery { getPairPartner(any()) } answers {
            val txn = firstArg<TransactionEntity>()
            rows.firstOrNull { it.transferPairId == txn.transferPairId && it.id != txn.id && !it.isDeleted }
        }
        coEvery { hasSplits(any()) } returns false
        coEvery { updateTransaction(any()) } answers {
            val updated = firstArg<TransactionEntity>()
            rows[rows.indexOfFirst { it.id == updated.id }] = updated
        }
    }
    private val tags = mockk<TagRepository>(relaxed = true) {
        coEvery { getTagNamesForTransaction(any()) } returns emptyList()
    }
    private val prefs = mockk<com.pennywiseai.tracker.data.preferences.UserPreferencesRepository>(relaxed = true) {
        every { unifiedCurrencyMode } returns flowOf(false)
    }
    private val goals = mockk<com.pennywiseai.tracker.data.repository.GoalRepository>(relaxed = true) {
        every { observeContributionsForTransaction(any()) } returns flowOf(emptyList())
    }

    private fun viewModel(id: Long) = TransactionDetailViewModel(
        transactions, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
        balances, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
        tags, mockk(relaxed = true), prefs, mockk(relaxed = true),
        mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), goals,
        mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true)
    ).apply { loadTransaction(id) }

    /** Two legs plus the accounts as they stand with both legs in. [manual] accounts derive from opening rows. */
    private fun pair(
        sourceAmount: String = "60", destinationAmount: String = "60", destinationCurrency: String = "INR",
        manual: Boolean = true, withOpening: Boolean = true
    ) {
        rows = mutableListOf(row(1, SOURCE, sourceAmount), row(2, DESTINATION, destinationAmount, destinationCurrency))
        val type = if (manual) AccountBalanceRepository.SOURCE_MANUAL else "TRANSACTION"
        fun account(acct: String, balance: String, id: Long) = AccountBalanceEntity(
            id = id, bankName = bank(acct), accountLast4 = acct, balance = BigDecimal(balance), timestamp = time,
            sourceType = type, transactionId = if (acct == SOURCE) 1L else 2L
        )
        latest[SOURCE] = account(SOURCE, "940", SOURCE.toLong())
        latest[DESTINATION] = account(DESTINATION, "160", DESTINATION.toLong())
        if (manual && withOpening) {
            // opening = current - sum of the account's own leg
            opening[SOURCE] = account(SOURCE, "1000", 91).copy(sourceType = AccountBalanceRepository.SOURCE_OPENING)
            opening[DESTINATION] = account(DESTINATION, "100", 92).copy(sourceType = AccountBalanceRepository.SOURCE_OPENING)
        }
    }

    private fun edit(id: Long, amount: String) {
        val vm = viewModel(id)
        vm.enterEditMode()
        vm.updateAmount(amount)
        vm.saveChanges()
    }

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        mockkObject(WidgetRefresher)
        every { WidgetRefresher.refreshTransactionWidgets(any()) } just runs
        mockkStatic("com.pennywiseai.tracker.data.database.RoomCompatKt")
        coEvery { database.withTransaction(any<suspend () -> Any?>()) } coAnswers {
            secondArg<suspend () -> Any?>().invoke()
        }
    }

    @After fun tearDown() {
        unmockkStatic("com.pennywiseai.tracker.data.database.RoomCompatKt")
        unmockkObject(WidgetRefresher)
        Dispatchers.resetMain()
    }

    @Test
    fun `editing the source leg moves both manual accounts`() {
        pair()
        edit(1, "65.5")
        assertAmounts("65.5", "65.5")
        assertBalance(SOURCE, "934.5")
        assertBalance(DESTINATION, "165.5")
    }

    @Test
    fun `editing the destination leg moves both manual accounts`() {
        pair()
        edit(2, "65.5")
        assertAmounts("65.5", "65.5")
        assertBalance(SOURCE, "934.5")
        assertBalance(DESTINATION, "165.5")
    }

    @Test
    fun `manual accounts without opening rows get them pinned before the write`() {
        pair(withOpening = false)
        edit(1, "65.5")
        assertAmounts("65.5", "65.5")
        assertBalance(SOURCE, "934.5")
        assertBalance(DESTINATION, "165.5")
    }

    @Test
    fun `an SMS-tracked account gets its delta`() {
        pair(manual = false)
        edit(1, "65.5")
        assertAmounts("65.5", "65.5")
        assertBalance(SOURCE, "934.5")
        assertBalance(DESTINATION, "165.5")
    }

    @Test
    fun `legs that already differed leave the partner alone`() {
        pair(sourceAmount = "60", destinationAmount = "59")
        edit(1, "65.5")
        assertAmounts("65.5", "59")
        assertBalance(DESTINATION, "160")
    }

    @Test
    fun `legs in different currencies leave the partner alone`() {
        pair(destinationCurrency = "USD")
        edit(1, "65.5")
        assertAmounts("65.5", "60")
        assertBalance(DESTINATION, "160")
    }

    @Test
    fun `a non-amount edit leaves the partner alone`() {
        pair()
        val vm = viewModel(1)
        vm.enterEditMode()
        vm.updateDescription("a note")
        vm.saveChanges()
        assertAmounts("60", "60")
        assertEquals("", stored(2).description.orEmpty())
    }

    @Test
    fun `a partner changed meanwhile is judged as stored now`() {
        pair()
        val vm = viewModel(1)
        vm.enterEditMode()
        rows[1] = rows[1].copy(amount = BigDecimal("59"))
        vm.updateAmount("65.5")
        vm.saveChanges()
        assertAmounts("65.5", "59")
    }

    @Test
    fun `retyping the leg away from transfer in the same save leaves the partner alone`() {
        pair()
        val vm = viewModel(1)
        vm.enterEditMode()
        vm.updateTransactionType(TransactionType.EXPENSE)
        vm.updateAmount("65.5")
        vm.saveChanges()
        assertAmounts("65.5", "60")
    }

    @Test
    fun `a row no longer a transfer but still paired leaves the partner alone`() {
        pair()
        rows[0] = rows[0].copy(transactionType = TransactionType.EXPENSE)
        edit(1, "65.5")
        assertAmounts("65.5", "60")
    }

    @Test
    fun `a partner that is no longer a transfer is left alone`() {
        pair()
        rows[1] = rows[1].copy(transactionType = TransactionType.INCOME)
        edit(1, "65.5")
        assertAmounts("65.5", "60")
    }

    @Test
    fun `a partner with category splits is left alone`() {
        pair()
        coEvery { transactions.hasSplits(2) } returns true
        edit(1, "65.5")
        assertAmounts("65.5", "60")
    }

    @Test
    fun `a partner with split-bill shares is left alone`() {
        pair()
        rows[1] = rows[1].copy(lentSharesTotal = BigDecimal("20"))
        edit(1, "65.5")
        assertAmounts("65.5", "60")
    }

    @Test
    fun `a partner linked to a loan is left alone`() {
        pair()
        rows[1] = rows[1].copy(loanId = 7)
        edit(1, "65.5")
        assertAmounts("65.5", "60")
    }

    @Test
    fun `only the amount of the partner changes`() {
        pair()
        val partner = stored(2)
        edit(1, "65.5")
        assertEquals(partner.copy(amount = BigDecimal("65.5")), stored(2))
    }

    private companion object {
        const val SOURCE = "1111"
        const val DESTINATION = "2222"
    }
}
