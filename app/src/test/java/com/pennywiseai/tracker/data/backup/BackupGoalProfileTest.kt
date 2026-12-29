package com.pennywiseai.tracker.data.backup

import android.content.Context
import android.net.Uri
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.GoalEntity
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import io.mockk.every
import io.mockk.mockk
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
import java.time.LocalDateTime

/** The profile a goal is for comes back from a backup as this phone's id for it (#1695). */
class BackupGoalProfileTest {
    @get:Rule val temp = TemporaryFolder()

    private val db = Room.inMemoryDatabaseBuilder(
        mockk<Context>(relaxed = true).also { every { it.applicationContext } returns it },
        PennyWiseDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).build()

    @After
    fun close() = db.close()

    private fun goal(id: Long, name: String, profileId: Long? = null) =
        GoalEntity(id = id, uid = "uid-$id", name = name, targetAmount = BigDecimal("1000"), profileId = profileId)

    // This phone has its own profile 3; the backup's 3 is another one, and its 9 was never exported
    // (this phone's 9 is unrelated).
    private val backup = PennyWiseBackup(
        created = "2026-12-02T10:15:30",
        metadata = BackupMetadata(exportId = "test-export", appVersion = "test"),
        database = DatabaseSnapshot(
            profiles = listOf(ProfileEntity(3, "Side work", "#000000")),
            goals = listOf(goal(1, "Everywhere"), goal(2, "Side work", 3), goal(3, "Lost", 9))
        )
    )

    private fun restore(json: String, strategy: ImportStrategy): Map<String, Long?> = runBlocking {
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
        db.goalDao().getAllGoals().associate { it.name to it.profileId }
    }

    private fun assertProfilesRemapped(strategy: ImportStrategy) {
        runBlocking { db.profileDao().insert(ProfileEntity(3, "Family", "#000000")); db.profileDao().insert(ProfileEntity(9, "Unrelated", "#000000")) }
        val restored = restore(backupJson.encodeToString(backup), strategy)
        val sideWork = runBlocking { db.profileDao().getAllProfiles() }.single { it.name == "Side work" }.id
        assertTrue(sideWork != 3L)
        // "Lost" has no profile in the backup: listed everywhere rather than under a stranger's profile.
        assertEquals(mapOf("Everywhere" to null, "Side work" to sideWork, "Lost" to null), restored)
        val names = runBlocking { db.profileDao().getAllProfiles() }.map { it.name }.toSet()
        val own = if (strategy == ImportStrategy.MERGE) setOf("Family", "Unrelated") else emptySet()
        assertEquals(own + "Side work", names)
    }

    @Test
    fun `a full restore maps a goal's profile to its id here`() = assertProfilesRemapped(ImportStrategy.REPLACE_ALL)

    @Test
    fun `a merge maps a goal's profile to its id here`() = assertProfilesRemapped(ImportStrategy.MERGE)

    @Test
    fun `a backup from before goals had a profile restores them in every one`() {
        val old = backup.copy(database = backup.database.copy(goals = listOf(goal(1, "Everywhere"))))
        val json = backupJson.encodeToString(old).replace(Regex(""",\s*"profileId":\s*null"""), "")
        assertFalse(json.contains("profileId"))
        assertEquals(mapOf("Everywhere" to null), restore(json, ImportStrategy.REPLACE_ALL))
    }

    private fun restoredWithRenamedPersonal(strategy: ImportStrategy): List<String> = runBlocking {
        db.profileDao().insertAll(listOf(ProfileEntity(1, "Personal", "#000000"), ProfileEntity(2, "Business", "#000000", 1)))
        // The user renamed Personal, then used its old name for a profile of their own.
        val renamed = backup.copy(
            database = backup.database.copy(
                profiles = listOf(ProfileEntity(1, "Me", "#111111"), ProfileEntity(2, "Business", "#000000", 1), ProfileEntity(3, "Personal", "#222222", 2)),
                goals = listOf(goal(1, "Mine", 1), goal(2, "Own", 3))
            )
        )
        assertEquals(mapOf("Mine" to 1L, "Own" to 3L), restore(backupJson.encodeToString(renamed), strategy))
        db.profileDao().getAllProfiles().map { it.name }
    }

    @Test
    fun `a full restore brings a renamed Personal back under its new name, not as another profile`() =
        assertEquals(listOf("Me", "Business", "Personal"), restoredWithRenamedPersonal(ImportStrategy.REPLACE_ALL))

    @Test
    fun `a merge keeps this phone's name for Personal`() =
        assertEquals(listOf("Personal", "Business", "Personal"), restoredWithRenamedPersonal(ImportStrategy.MERGE))

    @Test
    fun `a backup that lists no profiles never files an account under this phone's added ones`() = runBlocking {
        db.profileDao().insertAll(listOf(ProfileEntity(1, "Personal", "#000000"), ProfileEntity(2, "Business", "#000000", 1), ProfileEntity(3, "Mother", "#000000", 2)))
        fun account(last4: String, profile: Long) = AccountBalanceEntity(
            bankName = "Test Bank", accountLast4 = last4, balance = BigDecimal.TEN, timestamp = LocalDateTime.of(2026, 12, 1, 9, 0), profileId = profile
        )
        val masked = backup.copy(database = DatabaseSnapshot(accountBalances = listOf(account("0002", 2), account("0003", 3), account("0004", 3))))
        // This phone already has 0004, in Mother: it stays there.
        db.accountBalanceDao().insertBalance(account("0004", 3))
        restore(backupJson.encodeToString(masked), ImportStrategy.MERGE)
        assertEquals(mapOf("0002" to 2L, "0003" to 1L, "0004" to 3L), db.accountBalanceDao().getAllLatestBalancesOnce().associate { it.accountLast4 to it.profileId })
    }
}
