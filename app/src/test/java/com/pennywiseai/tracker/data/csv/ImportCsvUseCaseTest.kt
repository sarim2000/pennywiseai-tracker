package com.pennywiseai.tracker.data.csv

import android.content.Context
import android.net.Uri
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.preferences.CurrencyPreferences
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.data.statement.ImportRules
import com.pennywiseai.tracker.data.statement.ImportRulesSource
import com.pennywiseai.tracker.domain.service.RuleEngine
import io.mockk.coEvery
import io.mockk.coVerify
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
import java.io.ByteArrayInputStream

private const val ROOM_COMPAT = "com.pennywiseai.tracker.data.database.RoomCompatKt"

/** What a CSV import writes and reports, at the repository boundary. */
class ImportCsvUseCaseTest {
    private val header = "Date,Time,Merchant,Category,Type,Amount,Currency,Bank,Account,Balance After,Description"
    private var file = listOf(
        header,
        "2026-01-15,09:30:00,Coffee Hut,,Expense,250.00,INR,DemoBank,1234,,",
        "2026-01-16,09:30:00,Book Nook,,Expense,90.00,INR,DemoBank,1234,,"
    ).joinToString("\n")

    private val uri = mockk<Uri>()
    private val context = mockk<Context> {
        every { contentResolver.openInputStream(uri) } answers { ByteArrayInputStream(file.toByteArray()) }
    }
    private val transactions = mockk<TransactionRepository>(relaxed = true) {
        coEvery { getBanksByHash(any()) } returns emptyMap()
        coEvery { getImportMatchKeys(any(), any()) } returns emptyList()
    }
    private val importRules = mockk<ImportRulesSource>(relaxed = true) {
        coEvery { load() } returns ImportRules(emptyMap(), emptyMap(), emptyList(), RuleEngine())
    }
    private val database = mockk<PennyWiseDatabase>()
    private val balances = mockk<AccountBalanceRepository>(relaxed = true)
    private val useCase = ImportCsvUseCase(
        context,
        CsvTransactionImporter(),
        transactions,
        mockk<CurrencyPreferences> { every { baseCurrency } returns flowOf("INR") },
        importRules,
        database,
        balances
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
    fun `a row the database ignores is a duplicate, not an import`() = runBlocking {
        coEvery { transactions.insertTransactions(any()) } returns listOf(7L, -1L)

        val result = useCase.execute(uri) as ImportCsvUseCase.Result.Success

        assertEquals(1, result.imported)
        assertEquals(1, result.skippedDuplicate)
        coVerify { importRules.record(7L, any()) }
    }

    @Test
    fun `the hash lookup and the rules are read inside the write transaction`() = runBlocking {
        coEvery { transactions.insertTransactions(any()) } returns listOf(7L, 8L)

        useCase.execute(uri)

        coVerifyOrder {
            database.withTransaction(any<suspend () -> Any?>())
            transactions.getBanksByHash(any())
            importRules.load()
            transactions.insertTransactions(any())
        }
    }

    @Test
    fun `the accounts of the rows it adds are pinned before and recomputed after`() = runBlocking {
        coEvery { transactions.insertTransactions(any()) } returns listOf(7L, -1L)

        useCase.execute(uri)

        coVerifyOrder {
            database.withTransaction(any<suspend () -> Any?>())
            balances.pinManualOpenings(*anyVararg())
            transactions.insertTransactions(any())
            balances.recomputeManualBalances(match { rows -> rows.map { it.merchantName } == listOf("Coffee Hut") })
        }
    }

    private fun key(date: Int, merchant: String, amount: String, bank: String = "DemoBank") = CsvTransactionImporter.contentKey(
        java.time.LocalDateTime.of(2026, 1, date, 9, 30), merchant, java.math.BigDecimal(amount),
        com.pennywiseai.tracker.data.database.entity.TransactionType.EXPENSE, "INR", bank, "1234"
    )

    private fun inserted(): List<String> {
        val rows = io.mockk.slot<List<com.pennywiseai.tracker.data.database.entity.TransactionEntity>>()
        coVerify { transactions.insertTransactions(capture(rows)) }
        return rows.captured.map { "${it.merchantName}@${it.bankName}" }
    }

    @Test
    fun `an entry already in the app is a duplicate, whatever made it`() = runBlocking {
        // Coffee Hut is in the app from an SMS: no CSV hash matches it, its content does.
        coEvery { transactions.getImportMatchKeys(any(), any()) } returns listOf(key(15, "Coffee Hut", "250"))
        coEvery { transactions.insertTransactions(any()) } returns listOf(7L)

        val result = useCase.execute(uri) as ImportCsvUseCase.Result.Success

        assertEquals(1, result.imported)
        assertEquals(1, result.skippedDuplicate)
        assertEquals(listOf("Book Nook@DemoBank"), inserted())
    }

    @Test
    fun `rows the file repeats import once for each the app doesn't hold`() = runBlocking {
        val tea = "2026-01-15,09:30:00,Tea Stall,,Expense,20.00,INR,DemoBank,1234,,"
        file = listOf(header, tea, tea, tea, tea.replace("DemoBank", "OtherBank")).joinToString("\n")
        // One of the three is in the app already; the other bank's is a different entry.
        coEvery { transactions.getImportMatchKeys(any(), any()) } returns listOf(key(15, "Tea Stall", "20"))
        coEvery { transactions.insertTransactions(any()) } returns listOf(7L, 8L, 9L)

        val result = useCase.execute(uri) as ImportCsvUseCase.Result.Success

        assertEquals(3, result.imported)
        assertEquals(1, result.skippedDuplicate)
        assertEquals(listOf("Tea Stall@DemoBank", "Tea Stall@DemoBank", "Tea Stall@OtherBank"), inserted())
    }

    @Test
    fun `a row an older import stored is a duplicate once, under its own bank`() = runBlocking {
        val tea = "2026-01-15,09:30:00,Tea Stall,,Expense,20.00,INR,DemoBank,1234,,"
        file = listOf(header, tea, tea, tea.replace("DemoBank", "OtherBank")).joinToString("\n")
        val first = CsvTransactionImporter().parse(java.io.StringReader(file), "INR").transactions.first()
        // Stored before #1804 and renamed since: only the old hash, which has no bank in it, knows it.
        coEvery { transactions.getBanksByHash(any()) } returns mapOf(CsvTransactionImporter.legacyHash(first) to "DemoBank")
        coEvery { transactions.insertTransactions(any()) } returns listOf(7L, 8L)

        val result = useCase.execute(uri) as ImportCsvUseCase.Result.Success

        // The twin that older import dropped comes in, and so does the other bank's row.
        assertEquals(1, result.skippedDuplicate)
        assertEquals(listOf("Tea Stall@DemoBank", "Tea Stall@OtherBank"), inserted())
    }

    @Test
    fun `a stored row found by its hash uses up its content match, so its twin still imports`() = runBlocking {
        val tea = "2026-01-15,09:30:00,Tea Stall,,Expense,20.00,INR,DemoBank,1234,,"
        file = listOf(header, tea, tea).joinToString("\n")
        val first = CsvTransactionImporter().parse(java.io.StringReader(file), "INR").transactions.first()
        coEvery { transactions.getBanksByHash(any()) } returns mapOf(first.transactionHash to "DemoBank")
        coEvery { transactions.getImportMatchKeys(any(), any()) } returns listOf(key(15, "Tea Stall", "20"))
        coEvery { transactions.insertTransactions(any()) } returns listOf(7L)

        val result = useCase.execute(uri) as ImportCsvUseCase.Result.Success

        assertEquals(1, result.imported)
        assertEquals(1, result.skippedDuplicate)
    }
}
