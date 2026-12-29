package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.dao.AccountBalanceDao
import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.withTransaction
import io.mockk.coEvery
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
 * A manual account's balance is opening + its rows, and only rows in the
 * account's own currency count: the sum doesn't convert, so a $10 row came off
 * a ₹ balance as ₹10, on the import that added it or on any later recompute.
 */
class ManualBalanceCurrencyTest {
    private val time = LocalDateTime.of(2026, 1, 15, 12, 0)
    private var opening: AccountBalanceEntity? = null
    private var current = balanceRow(AccountBalanceRepository.SOURCE_MANUAL, "1000")
    private val ledger = mutableListOf<TransactionEntity>()

    private val balanceDao = mockk<AccountBalanceDao>(relaxed = true) {
        // Any other account (a transfer's far leg) has no balance yet.
        coEvery { getOpeningRow(any(), any()) } returns null
        coEvery { getLatestBalance(any(), any()) } returns null
        coEvery { getOpeningRow(BANK, ACCT) } answers { opening }
        coEvery { getLatestBalance(BANK, ACCT) } answers { current }
        coEvery { getLatestBalanceByLast4(ACCT) } answers { current }
        coEvery { getManualCurrentRow(BANK, ACCT) } answers { current }
        coEvery { countSmsSourcedBalances(BANK, ACCT) } returns 0
        coEvery { getEarliestBalanceTimestamp(BANK, ACCT) } returns time
        coEvery { insertBalance(any()) } answers {
            val row = firstArg<AccountBalanceEntity>()
            if (row.sourceType == AccountBalanceRepository.SOURCE_OPENING) opening = row else current = row
            1L
        }
        coEvery { updateBalanceById(any(), any()) } answers { opening = opening!!.copy(balance = secondArg()) }
        coEvery { updateBalanceAndTimestampById(any(), any(), any()) } answers {
            current = current.copy(balance = secondArg(), timestamp = thirdArg())
        }
    }
    private val transactionDao = mockk<TransactionDao>(relaxed = true) {
        coEvery { getTransactionsForAccountStrict(BANK, ACCT) } answers { ledger.toList() }
        coEvery { getTransfersForAccount(ACCT) } answers { ledger.filter { it.transactionType == TransactionType.TRANSFER } }
    }
    private val database = mockk<PennyWiseDatabase>()
    private val repo = AccountBalanceRepository(balanceDao, transactionDao, database, mockk(relaxed = true), kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))

    private fun balanceRow(source: String, balance: String) = AccountBalanceEntity(
        bankName = BANK, accountLast4 = ACCT, balance = BigDecimal(balance), timestamp = time,
        sourceType = source, currency = "INR"
    )

    private fun row(id: Long, amount: String, currency: String) = TransactionEntity(
        id = id, amount = BigDecimal(amount), merchantName = "Synthetic", category = "Others",
        transactionType = TransactionType.EXPENSE, dateTime = time, transactionHash = "h$id",
        bankName = BANK, accountNumber = ACCT, currency = currency
    )

    /** What an import does: pin, write the rows, re-derive. */
    private suspend fun import(vararg rows: TransactionEntity) {
        repo.pinManualOpenings(*rows)
        ledger += rows
        repo.recomputeManualBalances(rows.toList())
    }

    private fun assertBalance(expected: String) = assertEquals(0, BigDecimal(expected).compareTo(current.balance))

    @Before
    fun setUp() {
        mockkStatic(ROOM_COMPAT)
        coEvery { database.withTransaction(any<suspend () -> Any?>()) } coAnswers {
            secondArg<suspend () -> Any?>().invoke()
        }
        opening = balanceRow(AccountBalanceRepository.SOURCE_OPENING, "1000")
    }

    @After
    fun tearDown() = unmockkStatic(ROOM_COMPAT)

    @Test
    fun `a batch mixing currencies moves the balance by its own-currency rows`() = runBlocking {
        import(row(1, "100", "INR"), row(2, "10", "USD"))

        assertBalance("900")
    }

    /** #801: the balance typed when the account was added already counts what was paid before. */
    @Test
    fun `an account picked for a payment older than a hand-kept account leaves its balance`() = runBlocking {
        suspend fun pick(payment: TransactionEntity) {
            ledger += payment
            repo.reflectAccountPicked(payment.copy(accountNumber = null), payment)
        }
        pick(row(1, "100", "INR").copy(dateTime = time.minusDays(1)))
        assertBalance("1000")
        pick(row(2, "50", "INR").copy(dateTime = time.plusDays(1)))
        assertBalance("950")
        // One whose message states a newer balance takes it; a later change counts from there.
        pick(row(3, "40", "INR").copy(dateTime = time.plusDays(2), balanceAfter = BigDecimal("500"), smsBody = "sms"))
        assertBalance("500")
        // Older than that stated balance, which already counts it.
        pick(row(5, "30", "INR").copy(dateTime = time.plusDays(1).plusHours(1)))
        assertBalance("500")
        import(row(4, "10", "INR").copy(dateTime = time.plusDays(3)))
        assertBalance("490")
    }

    @Test
    fun `a foreign row an earlier import added doesn't come off a later one`() = runBlocking {
        import(row(1, "10", "USD"))
        assertBalance("1000")

        import(row(2, "100", "INR"))

        assertBalance("900")
    }

    @Test
    fun `a legacy account's pinned opening ignores rows in another currency`() = runBlocking {
        opening = null
        current = balanceRow(AccountBalanceRepository.SOURCE_MANUAL, "900")
        ledger += listOf(row(1, "100", "INR"), row(2, "10", "USD"))

        repo.ensureManualOpening(BANK, ACCT)

        assertEquals(0, BigDecimal("1000").compareTo(opening!!.balance))
    }

    @Test
    fun `a transfer in another currency doesn't move the account`() = runBlocking {
        val transfer = row(1, "10", "USD").copy(
            transactionType = TransactionType.TRANSFER,
            fromBankName = BANK, fromAccount = ACCT, toBankName = "Other Bank", toAccount = "9999"
        )

        import(transfer, row(2, "100", "INR"))

        assertBalance("900")
    }

    /** What an edit does: pin from the old version, write the new one, reflect it. */
    private suspend fun edit(original: TransactionEntity, updated: TransactionEntity) {
        repo.pinManualOpenings(original, updated)
        ledger.replaceAll { if (it.id == original.id) updated else it }
        repo.reflectTransactionEdit(original, updated)
    }

    @Test
    fun `#1541 editing a row's currency and then its amount never moves the balance`() = runBlocking {
        val inr = row(1, "50", "INR")
        import(inr)
        assertBalance("950")

        val usd = inr.copy(currency = "USD")
        edit(inr, usd)
        assertBalance("1000")

        edit(usd, usd.copy(amount = BigDecimal("70")))
        assertBalance("1000")
    }

    @Test
    fun `changing the currency back restores the row's effect`() = runBlocking {
        val usd = row(1, "70", "USD")
        import(usd)
        assertBalance("1000")

        edit(usd, usd.copy(currency = "INR"))

        assertBalance("930")
    }

    @Test
    fun `deleting a row in another currency changes nothing`() = runBlocking {
        val usd = row(1, "70", "USD")
        import(usd, row(2, "100", "INR"))

        ledger.remove(usd)
        repo.recomputeManualBalances(listOf(usd))

        assertBalance("900")
    }

    @Test
    fun `an account with no rows in its currency keeps its opening amount`() = runBlocking {
        import(row(1, "70", "USD"), row(2, "5", "EUR"))

        assertBalance("1000")
    }

    @Test
    fun `changing only a transfer's currency moves its manual destination`() = runBlocking {
        val transfer = row(1, "10", "USD").copy(
            transactionType = TransactionType.TRANSFER, bankName = "Other Bank", accountNumber = "9999",
            fromBankName = "Other Bank", fromAccount = "9999", toBankName = BANK, toAccount = ACCT
        )
        import(transfer)
        assertBalance("1000")

        edit(transfer, transfer.copy(currency = "INR"))

        assertBalance("1010")
    }

    @Test
    fun `a legacy transfer leg with no bank is pinned before its edit`() = runBlocking {
        opening = null
        current = balanceRow(AccountBalanceRepository.SOURCE_MANUAL, "900")
        val transfer = row(1, "100", "INR").copy(
            transactionType = TransactionType.TRANSFER, bankName = "Other Bank", accountNumber = "9999",
            fromBankName = null, fromAccount = ACCT, toBankName = "Other Bank", toAccount = "9999"
        )
        ledger += transfer

        edit(transfer, transfer.copy(amount = BigDecimal("200")))

        assertBalance("800")
    }

    @Test
    fun `an SMS transfer side with no bank still re-derives a manual account with that last 4`() = runBlocking {
        opening = null
        current = balanceRow(AccountBalanceRepository.SOURCE_MANUAL, "900")
        val transfer = row(1, "100", "INR").copy(
            transactionType = TransactionType.TRANSFER, bankName = "Other Bank", accountNumber = "9999",
            fromBankName = null, fromAccount = ACCT, toBankName = "Other Bank", toAccount = "9999",
            smsBody = "synthetic transfer sms"
        )
        ledger += transfer

        edit(transfer, transfer.copy(amount = BigDecimal("200")))

        assertBalance("800")
    }

    private companion object {
        const val ROOM_COMPAT = "com.pennywiseai.tracker.data.database.RoomCompatKt"
        const val BANK = "Cash Wallet"
        const val ACCT = "1111"
    }
}
