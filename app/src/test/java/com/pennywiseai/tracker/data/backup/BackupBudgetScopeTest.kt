package com.pennywiseai.tracker.data.backup

import android.content.Context
import android.net.Uri
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.BudgetEntity
import com.pennywiseai.tracker.data.database.entity.BudgetPeriodType
import com.pennywiseai.tracker.data.database.entity.BudgetScope
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.math.BigDecimal
import java.time.LocalDate

/** The accounts or profile a budget is limited to come back from a backup, never widened (#1750, #1695). */
class BackupBudgetScopeTest {
    @get:Rule val temp = TemporaryFolder()

    private val db = Room.inMemoryDatabaseBuilder(
        mockk<Context>(relaxed = true).also { every { it.applicationContext } returns it },
        PennyWiseDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).build()

    @After
    fun close() = db.close()

    private fun budget(id: Long, name: String, scope: BudgetScope = BudgetScope()) = BudgetEntity(
        id = id, name = name, limitAmount = BigDecimal("1000"), periodType = BudgetPeriodType.MONTHLY,
        startDate = LocalDate.of(2026, 12, 1), endDate = LocalDate.of(2026, 12, 31)
    ).withScope(scope)

    // This phone has its own profile 3; the backup's 3 is another one, and its 9 was never exported
    // (this phone's 9 is unrelated).
    private val accounts = BudgetScope(accountKeys = setOf("Test, Bank_One_0001", "Test Wallet_WALLET"))
    private val backup = PennyWiseBackup(
        created = "2026-12-02T10:15:30",
        metadata = BackupMetadata(exportId = "test-export", appVersion = "test"),
        database = DatabaseSnapshot(
            profiles = listOf(ProfileEntity(3, "Side work", "#000000")),
            budgets = listOf(
                budget(1, "All"), budget(2, "Accounts", accounts),
                budget(3, "Side work", BudgetScope(profileId = 3)), budget(4, "Lost", BudgetScope(profileId = 9))
            )
        )
    )

    private fun restore(json: String, strategy: ImportStrategy): Map<String, BudgetScope> = runBlocking {
        val uri = mockk<Uri>()
        val context = mockk<Context>(relaxed = true) {
            every { cacheDir } returns temp.root
            every { contentResolver.openInputStream(uri) } answers { ByteArrayInputStream(json.toByteArray()) }
            every { getSharedPreferences(any(), any()).edit().putStringSet(any(), any()).commit() } returns true
        }
        val importer = BackupImporter(
            context, db, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            mockk(relaxed = true), mockk(relaxed = true)
        )
        val result = importer.importBackup(uri, strategy)
        assertTrue("$result", result is ImportResult.Success)
        db.budgetDao().getAllBudgets().first().associate { it.name to it.scope }
    }

    private fun assertScopesRemapped(strategy: ImportStrategy) {
        runBlocking { db.profileDao().insert(ProfileEntity(3, "Family", "#000000")); db.profileDao().insert(ProfileEntity(9, "Unrelated", "#000000")) }
        val restored = restore(backupJson.encodeToString(backup), strategy)
        val sideWork = runBlocking { db.profileDao().getAllProfiles() }.single { it.name == "Side work" }.id
        assertTrue(sideWork != 3L)
        assertEquals(
            mapOf(
                "All" to BudgetScope(), "Accounts" to accounts, "Side work" to BudgetScope(profileId = sideWork),
                // Its profile isn't in the backup: it counts nothing, not everything.
                "Lost" to BudgetScope(accountKeys = emptySet())
            ),
            restored
        )
    }

    @Test
    fun `a full restore maps a budget's profile to its id here`() = assertScopesRemapped(ImportStrategy.REPLACE_ALL)

    @Test
    fun `a merge maps a budget's profile to its id here`() = assertScopesRemapped(ImportStrategy.MERGE)

    @Test
    fun `a merge leaves a budget of the same name as it is`() {
        runBlocking { db.budgetDao().insertBudget(budget(0, "Accounts")) }
        assertEquals(BudgetScope(), restore(backupJson.encodeToString(backup), ImportStrategy.MERGE)["Accounts"])
    }

    @Test
    fun `a backup from before budgets could be limited restores them counting everything`() {
        val old = backup.copy(database = backup.database.copy(budgets = listOf(budget(1, "All"))))
        val json = backupJson.encodeToString(old)
            .replace(Regex(""",\s*"scopeProfileId":\s*null"""), "").replace(Regex(""",\s*"scopeAccounts":\s*null"""), "")
        assertFalse(json.contains("scope"))
        assertEquals(mapOf("All" to BudgetScope()), restore(json, ImportStrategy.REPLACE_ALL))
    }
}
