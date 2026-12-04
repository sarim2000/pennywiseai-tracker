package com.pennywiseai.shared.data.local

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.shared.data.backup.SharedBackupExtras
import com.pennywiseai.shared.data.backup.SharedBackupTables
import com.pennywiseai.shared.data.backup.toSnapshot
import com.pennywiseai.shared.data.backup.toTables
import com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity
import com.pennywiseai.shared.data.local.entity.SharedCardEntity
import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.model.SharedTransactionType
import com.pennywiseai.shared.data.repository.mapper.toEntity
import com.pennywiseai.shared.data.statement.SharedStatementCandidate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AccountCaptureAliasTest {
    private val db = Room.inMemoryDatabaseBuilder<SharedDatabase>()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.Default)
        .build()
    private val ledger = db.ledgerDao()

    @AfterTest
    fun close() = db.close()

    @Test
    fun optInRouteFollowsMergesAndRenamesAndIsRemovedOnDelete() = runTest {
        val first = account("Test Source", "1001")
        val second = account("Test Middle", "2002")
        val third = account("Test Destination", "3003")
        listOf(first, second, third).forEach { ledger.saveAccount(it) }

        ledger.mergeAccounts(first.bankName, first.accountLast4, second.bankName, second.accountLast4, routeFutureMessages = true)
        assertEquals(second.bankName, route(first)?.targetBank)
        assertNull(ledger.routeBankAccountCapture(first.bankName, first.accountLast4, "USD"))

        ledger.mergeAccounts(second.bankName, second.accountLast4, third.bankName, third.accountLast4)
        assertNull(route(second))
        assertEquals(third.bankName, route(first)?.targetBank)

        val renamed = third.copy(bankName = "Test Renamed")
        ledger.editAccount(third.bankName, renamed)
        assertEquals(renamed.bankName, route(first)?.targetBank)

        ledger.deleteManagedAccount(renamed.bankName, renamed.accountLast4)
        ledger.saveAccount(renamed)
        assertNull(route(first))
    }

    @Test
    fun recreatingTheSourceRemovesTheRouteAndACardSuffixCannotOptIn() = runTest {
        val source = account("Test Source", "1001")
        val target = account("Test Destination", "3003")
        ledger.saveAccount(source)
        ledger.saveAccount(target)
        ledger.mergeAccounts(source.bankName, source.accountLast4, target.bankName, target.accountLast4, routeFutureMessages = true)
        assertNotNull(route(source))
        ledger.saveAccount(source)
        assertNull(route(source))
        ledger.deleteManagedAccount(source.bankName, source.accountLast4)
        assertNull(route(source))

        ledger.saveAccount(source)
        ledger.writeManagedCard(null, source.accountLast4, "DEBIT", source.bankName, null, true, 2)
        assertFailsWith<IllegalArgumentException> {
            ledger.mergeAccounts(source.bankName, source.accountLast4, target.bankName, target.accountLast4, routeFutureMessages = true)
        }
        assertNotNull(db.accountBalanceDao().getLatest(source.bankName, source.accountLast4))
    }

    @Test
    fun statementImportPermanentlyClearsTheRecreatedSourceRoute() = runTest {
        val source = account("Test Source", "1001")
        val target = account("Test Destination", "3003")
        mergeCaptureSourcesInto(target, source)

        val row = transactionFor(source)
        val candidate = SharedStatementCandidate(row, legacyHash = null, parsedType = row.transactionType.name, trustedReference = null)
        assertEquals(1, ledger.commitStatement(listOf(candidate), now = 2))
        assertNotNull(db.accountBalanceDao().getLatest(source.bankName, source.accountLast4))

        // Deleting only the balance exposes a stale alias if creation merely shadowed it.
        db.accountBalanceDao().deleteByAccount(source.bankName, source.accountLast4)
        assertNull(route(source))
    }

    @Test
    fun manualTransactionOpeningAnAccountPermanentlyClearsItsRoute() = runTest {
        val source = account("Test Source", "1001")
        mergeCaptureSourcesInto(account("Test Destination", "3003"), source)

        ledger.insert(transactionFor(source).toEntity(), opensAccount = true, now = 2, resolvesUnrecognizedSmsId = null, sourceSmsBody = null)
        assertNotNull(db.accountBalanceDao().getLatest(source.bankName, source.accountLast4))
        db.accountBalanceDao().deleteByAccount(source.bankName, source.accountLast4)
        assertNull(route(source))
    }

    @Test
    fun androidMergeClearsOnlyRoutesForRecreatedAccountsAndCards() = runTest {
        val source = account("Test Source", "1001")
        val cardSource = account("Test Card", "2002")
        val target = account("Test Destination", "3003")
        val other = account(source.bankName, "4004")
        mergeCaptureSourcesInto(target, source, cardSource, other)

        val importedAccount = source.copy(bankName = source.bankName.uppercase(), currency = "USD")
        val card = SharedCardEntity(
            bankName = cardSource.bankName,
            cardLast4 = cardSource.accountLast4,
            createdAtEpochMillis = 2,
            updatedAtEpochMillis = 2
        )
        val backup = db.backupDao()
        val result = backup.mergeAndroid(
            SharedBackupTables(
                categories = emptyList(), accounts = listOf(importedAccount), budgets = emptyList(), transactions = emptyList(),
                extras = SharedBackupExtras(cards = listOf(card))
            )
        )
        assertEquals(1, result.accounts)
        assertEquals(1, result.cards)
        val exported = backup.read()
        assertEquals(other.accountLast4, exported.extras?.accountCaptureAliases?.single()?.sourceLast4)

        db.accountBalanceDao().deleteByAccount(importedAccount.bankName, importedAccount.accountLast4)
        db.cardDao().deleteById(assertNotNull(exported.extras?.cards?.single()?.id))
        assertNull(route(source))
        assertNull(route(cardSource))
        assertEquals(target.bankName, route(other)?.targetBank)
    }

    @Test
    fun aliasSurvivesNativeRestoreButNotReplacingWithAnOlderBackup() = runTest {
        val source = account("Test Source", "1001")
        val target = account("Test Destination", "3003")
        ledger.saveAccount(source)
        ledger.saveAccount(target)
        ledger.mergeAccounts(source.bankName, source.accountLast4, target.bankName, target.accountLast4, routeFutureMessages = true)

        val backup = db.backupDao()
        val native = backup.read().toSnapshot()
        assertEquals(1, native.extras?.accountCaptureAliases?.size)
        assertEquals(target.bankName, native.extras?.accountCaptureAliases?.first()?.targetBank)
        backup.replace(native.toTables(3))
        assertEquals(target.bankName, route(source)?.targetBank)

        val extras = assertNotNull(native.extras)
        val bad = native.copy(extras = extras.copy(
            accountCaptureAliases = extras.accountCaptureAliases?.map { it.copy(targetLast4 = "9999") }
        ))
        assertFailsWith<IllegalStateException> { backup.replace(bad.toTables(4)) }
        assertEquals(target.bankName, route(source)?.targetBank)

        backup.replace(native.copy(extras = extras.copy(accountCaptureAliases = null)).toTables(5))
        assertNull(route(source))
    }

    private suspend fun route(source: SharedAccountBalanceEntity) =
        ledger.routeBankAccountCapture(source.bankName, source.accountLast4, source.currency)

    private suspend fun mergeCaptureSourcesInto(target: SharedAccountBalanceEntity, vararg sources: SharedAccountBalanceEntity) {
        ledger.saveAccount(target)
        for (source in sources) {
            ledger.saveAccount(source)
            ledger.mergeAccounts(source.bankName, source.accountLast4, target.bankName, target.accountLast4, routeFutureMessages = true)
            assertEquals(target.bankName, route(source)?.targetBank)
        }
    }

    private fun transactionFor(source: SharedAccountBalanceEntity) = SharedTransaction(
        amountMinor = 5,
        merchantName = "Test Merchant",
        category = "Test Category",
        transactionType = SharedTransactionType.EXPENSE,
        occurredAtEpochMillis = 2,
        bankName = source.bankName,
        accountLast4 = source.accountLast4,
        currency = source.currency
    )

    private fun account(bank: String, suffix: String) = SharedAccountBalanceEntity(
        bankName = bank, accountLast4 = suffix, timestampEpochMillis = 1L, balanceMinor = 20L,
        currency = "INR", createdAtEpochMillis = 1L
    )
}
