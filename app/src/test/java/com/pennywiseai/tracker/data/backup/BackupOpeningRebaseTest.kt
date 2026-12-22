package com.pennywiseai.tracker.data.backup

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

/**
 * A backup made before schema 74 carries openings back-solved with other-currency rows
 * counted; restoring it moves them the way MIGRATION_73_74 moved the live ones.
 * Synthetic accounts and figures only.
 */
class BackupOpeningRebaseTest {
    private val day = LocalDateTime.of(2026, 1, 15, 12, 0)
    private var nextId = 1L

    // The JOD cash account from ManualOpeningCurrencyMigrationTest: set to 560 with JOD 40
    // and USD 7 spent and USD 20 moved in, so the old sum left an opening of 587.
    private val transactions = listOf(
        tx(TransactionType.EXPENSE, "40", "JOD"),
        tx(TransactionType.EXPENSE, "7", "USD"),
        tx(TransactionType.TRANSFER, "20", "USD", bank = "Other Bank", account = "0002", from = "0002", to = "0001", toBank = CASH),
        tx(TransactionType.EXPENSE, "100", "USD", deleted = true),
    )
    private val opening = balance("OPENING", "587", day.minusDays(30))
    private val later = balance("OPENING", "999", day.minusDays(10))
    private val manual = balance("MANUAL", "560", day)

    @Test
    fun `a backup from before 74 restores the balance it showed`() {
        val restored = backup(databaseVersion = 73).withCurrencyRebasedOpenings().database.accountBalances

        assertEquals(BigDecimal("600"), restored[0].balance)
        // Only the opening the balance reads (the first) moves; other rows are as backed up.
        assertSame(later, restored[1])
        assertSame(manual, restored[2])
    }

    @Test
    fun `a backup with no version is old too, and one from 74 on is left alone`() {
        assertEquals(BigDecimal("600"), backup(databaseVersion = 0).withCurrencyRebasedOpenings().database.accountBalances[0].balance)

        val current = backup(databaseVersion = 74)
        assertSame(current, current.withCurrencyRebasedOpenings())
    }

    @Test
    fun `a backup from before 81 flags only its own hand-made accounts`() {
        val sms = balance("TRANSACTION", "10", day).copy(bankName = "Bank", smsSource = "synthetic")
        val smsManual = balance("MANUAL", "20", day.plusDays(1)).copy(bankName = "Bank")
        val rebuilt = balance("TRANSACTION", "30", day).copy(bankName = "Other")
        val old = PennyWiseBackup(
            metadata = BackupMetadata(databaseVersion = 80),
            database = DatabaseSnapshot(accountBalances = listOf(opening, manual, sms, smsManual, rebuilt)),
        )

        assertEquals(
            listOf(true, true, false, false, false),
            old.withCurrencyChosenBackfilled().database.accountBalances.map { it.currencyChosen }
        )
        val current = old.copy(metadata = BackupMetadata(databaseVersion = 81))
        assertSame(current, current.withCurrencyChosenBackfilled())
    }

    private fun backup(databaseVersion: Int) = PennyWiseBackup(
        metadata = BackupMetadata(databaseVersion = databaseVersion),
        database = DatabaseSnapshot(transactions = transactions, accountBalances = listOf(opening, later, manual)),
    )

    private fun tx(
        type: TransactionType,
        amount: String,
        currency: String,
        bank: String = CASH,
        account: String = "0001",
        from: String? = null,
        to: String? = null,
        toBank: String? = null,
        deleted: Boolean = false,
    ): TransactionEntity {
        val id = nextId++
        return TransactionEntity(
            id = id, amount = BigDecimal(amount), merchantName = "Synthetic", category = "Others",
            transactionType = type, dateTime = day, transactionHash = "hash-$id", bankName = bank,
            accountNumber = account, currency = currency, fromAccount = from, toAccount = to,
            toBankName = toBank, isDeleted = deleted,
        )
    }

    private fun balance(source: String, amount: String, at: LocalDateTime) = AccountBalanceEntity(
        bankName = CASH, accountLast4 = "0001", balance = BigDecimal(amount), timestamp = at,
        sourceType = source, currency = "JOD",
    )

    private companion object {
        const val CASH = "Cash"
    }
}
