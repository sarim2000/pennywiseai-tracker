package com.pennywiseai.tracker.presentation.settings

import android.content.Context
import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.backup.folder.FolderBackupWriter
import com.pennywiseai.tracker.core.AppForegroundState
import com.pennywiseai.tracker.data.backup.BackupExporter
import com.pennywiseai.tracker.data.backup.BackupImporter
import com.pennywiseai.tracker.data.backup.ExportResult
import com.pennywiseai.tracker.data.backup.FolderBackupPassphrase
import com.pennywiseai.tracker.data.backup.ImportResult
import com.pennywiseai.tracker.data.events.MascotMoment
import com.pennywiseai.tracker.data.events.MascotMoments
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.ui.UiText
import com.pennywiseai.tracker.widget.WidgetRefresher
import com.pennywiseai.tracker.worker.DailySummaryWorker
import com.pennywiseai.tracker.worker.FolderBackupRunner
import com.pennywiseai.tracker.worker.WeeklySummaryWorker
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/** The shield shows only for a backup the user wrote or restored, and only once it's done. */
@OptIn(ExperimentalCoroutinesApi::class)
class BackupMomentsTest {

    private val context = mockk<Context>(relaxed = true)
    private val preferences = mockk<UserPreferencesRepository>(relaxed = true)
    private val exporter = mockk<BackupExporter>()
    private val importer = mockk<BackupImporter>()
    private val writer = mockk<FolderBackupWriter>()
    private val passphrase = mockk<FolderBackupPassphrase> {
        coEvery { load() } returns null
        every { status } returns MutableStateFlow(FolderBackupPassphrase.Status.OFF)
    }
    // Outlives the ViewModel, as the app's scope does.
    private val appScope = CoroutineScope(SupervisorJob())
    private val moments = MascotMoments(AppForegroundState { true })
    private val heardFlow = MutableStateFlow(emptyList<MascotMoment>())
    private val heard get() = heardFlow.value
    private lateinit var listening: Job
    private lateinit var viewModel: SettingsViewModel
    private lateinit var backupFile: File

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        mockkObject(WidgetRefresher, DailySummaryWorker, WeeklySummaryWorker)
        every { WidgetRefresher.refreshTransactionWidgets(any()) } returns Unit
        every { DailySummaryWorker.sync(any(), any()) } returns Unit
        every { WeeklySummaryWorker.sync(any(), any()) } returns Unit
        every { preferences.baseCurrency } returns flowOf("INR")
        every { preferences.exportIncludeReceipts } returns flowOf(false)
        every { preferences.folderBackupIncludeReceipts } returns flowOf(false)
        every { preferences.dailySummaryEnabled } returns flowOf(false)
        every { preferences.weeklySummaryEnabled } returns flowOf(false)
        coEvery { preferences.getScheduledFolderBackupTreeUri() } returns "content://tree"
        every { writer.canWriteToFolder(any()) } returns true
        backupFile = File.createTempFile("backup", ".pennywisebackup").apply { writeText("{}") }
        coEvery { exporter.exportBackup(any(), any()) } answers { ExportResult.Success(backupFile) }
        listening = CoroutineScope(Dispatchers.Unconfined).launch { moments.moments.collect { moment -> heardFlow.update { it + moment } } }
        viewModel = SettingsViewModel(
            context = context,
            modelRepository = mockk(relaxed = true),
            userPreferencesRepository = preferences,
            transactionRepository = mockk(relaxed = true),
            deleteAllTransactionsUseCase = mockk(relaxed = true),
            accountBalanceRepository = mockk(relaxed = true),
            backupExporter = exporter,
            backupImporter = importer,
            importCsvUseCase = mockk(relaxed = true),
            folderBackupWriter = writer,
            folderBackupRunner = FolderBackupRunner(exporter, writer, passphrase, preferences),
            folderBackupPassphrase = passphrase,
            scheduledFolderBackupScheduler = mockk(relaxed = true),
            contactsResolver = mockk(relaxed = true),
            modelDownloader = mockk(relaxed = true),
            moneyAlertChecker = mockk(relaxed = true),
            budgetGroupRepository = mockk(relaxed = true),
            currencyConversionService = mockk(relaxed = true),
            mascotMoments = moments,
            entitlementGate = mockk(relaxed = true),
            applicationScope = appScope,
        )
    }

    /**
     * Saving to a file and folder backups run on Dispatchers.IO, which the test Main dispatcher
     * doesn't run: wait for their message, which they set after announcing, and after failing.
     */
    private fun awaitMessage() = runBlocking {
        withTimeout(5_000) { viewModel.importExportMessage.first { it != null } }
    }

    /**
     * A folder backup resumes on the IO thread inside an unconfined event loop, which queues the
     * listener's resume until the backup sets its message: wait for the moment as well.
     */
    private fun assertHeard(expected: List<MascotMoment>) = runBlocking {
        withTimeoutOrNull(5_000) { heardFlow.first { it == expected } }
        assertEquals(expected, heard)
    }

    @After
    fun tearDown() {
        listening.cancel()
        appScope.cancel()
        backupFile.delete()
        unmockkObject(WidgetRefresher, DailySummaryWorker, WeeklySummaryWorker)
        Dispatchers.resetMain()
    }

    @Test
    fun `backing up to the folder by hand says so once it's written`() {
        every { writer.writeBackup(any(), any()) } returns FolderBackupWriter.Result.Success

        viewModel.backupToFolderNow()
        awaitMessage()

        assertHeard(listOf(MascotMoment.BackupSaved))
    }

    @Test
    fun `enabling folder backup reports skipped receipts and announces the successful write once`() {
        coEvery { exporter.exportBackup(any(), any()) } returns ExportResult.Success(backupFile, skippedReceipts = 2)
        every { writer.writeBackup(any(), any()) } returns FolderBackupWriter.Result.Success

        viewModel.setScheduledFolderBackupEnabled(true)
        awaitMessage()

        assertEquals(UiText.Plural(R.plurals.settings_folder_backup_enabled_skipped_receipts, 2), viewModel.importExportMessage.value)
        assertHeard(listOf(MascotMoment.BackupSaved))
    }

    @Test
    fun `back up now unlocks the passphrase and writes off the main thread`() {
        val mainThread = Thread.currentThread()
        val threads = mutableListOf<Thread>()
        coEvery { passphrase.load() } answers { threads += Thread.currentThread(); null }
        every { writer.canWriteToFolder(any()) } answers { threads += Thread.currentThread(); true }
        every { writer.writeBackup(any(), any()) } answers {
            threads += Thread.currentThread()
            FolderBackupWriter.Result.Success
        }

        viewModel.backupToFolderNow()
        awaitMessage()

        assertEquals(3, threads.size)
        assertTrue("SAF and the Keystore stay off the main thread", threads.none { it == mainThread })
    }

    @Test
    fun `encryption chosen before automatic backups are on makes their first backup encrypted`() {
        var saved: CharArray? = null
        coEvery { passphrase.save(any()) } answers { saved = firstArg<CharArray>().copyOf() }
        coEvery { passphrase.load() } answers { saved?.copyOf() }
        var exportedWithPassphrase: String? = null
        coEvery { exporter.exportBackup(any(), any(), any()) } answers {
            exportedWithPassphrase = thirdArg<CharArray?>()?.concatToString()
            ExportResult.Success(backupFile)
        }
        every { writer.writeBackup(any(), any()) } returns FolderBackupWriter.Result.Success
        coEvery { preferences.isScheduledFolderBackupEnabled() } returns false

        viewModel.setFolderBackupPassphrase("synthetic phrase".toCharArray())
        // Backups are still off: the passphrase is kept, and nothing is written yet.
        coVerify(timeout = 5_000) { preferences.isScheduledFolderBackupEnabled() }
        verify(exactly = 0) { writer.writeBackup(any(), any()) }

        viewModel.setScheduledFolderBackupEnabled(true)
        awaitMessage()

        assertEquals(UiText.Res(R.string.settings_folder_backup_enabled), viewModel.importExportMessage.value)
        assertEquals("synthetic phrase", exportedWithPassphrase)
    }

    @Test
    fun `turning automatic backups on while the passphrase is still saving waits for it`() {
        val stored = CompletableDeferred<Unit>()
        var saved: CharArray? = null
        coEvery { passphrase.save(any()) } coAnswers {
            stored.await()
            saved = firstArg<CharArray>().copyOf()
        }
        coEvery { passphrase.load() } answers { saved?.copyOf() }
        var exportedWithPassphrase: String? = null
        coEvery { exporter.exportBackup(any(), any(), any()) } answers {
            exportedWithPassphrase = thirdArg<CharArray?>()?.concatToString()
            ExportResult.Success(backupFile)
        }
        every { writer.writeBackup(any(), any()) } returns FolderBackupWriter.Result.Success
        coEvery { preferences.isScheduledFolderBackupEnabled() } returns false

        viewModel.setFolderBackupPassphrase("synthetic phrase".toCharArray())
        assertTrue(viewModel.savingFolderBackupPassphrase.value)
        viewModel.setScheduledFolderBackupEnabled(true)
        coVerify(exactly = 0) { preferences.setScheduledFolderBackupEnabled(true) }

        stored.complete(Unit)
        awaitMessage()

        assertEquals(UiText.Res(R.string.settings_folder_backup_enabled), viewModel.importExportMessage.value)
        assertEquals("synthetic phrase", exportedWithPassphrase)
        runBlocking { withTimeout(5_000) { viewModel.savingFolderBackupPassphrase.first { !it } } }
    }

    @Test
    fun `leaving Settings doesn't cancel a passphrase save or the backup that replaces the plain one`() {
        val stored = CompletableDeferred<Unit>()
        var saved: CharArray? = null
        coEvery { passphrase.save(any()) } coAnswers {
            stored.await()
            saved = firstArg<CharArray>().copyOf()
        }
        coEvery { passphrase.load() } answers { saved?.copyOf() }
        var exportedWithPassphrase: String? = null
        coEvery { exporter.exportBackup(any(), any(), any()) } answers {
            exportedWithPassphrase = thirdArg<CharArray?>()?.concatToString()
            ExportResult.Success(backupFile)
        }
        every { writer.writeBackup(any(), any()) } returns FolderBackupWriter.Result.Success
        coEvery { preferences.isScheduledFolderBackupEnabled() } returns true

        viewModel.setFolderBackupPassphrase("synthetic phrase".toCharArray())
        viewModel.viewModelScope.cancel() // the user left Settings
        stored.complete(Unit)

        verify(timeout = 5_000) { writer.writeBackup(any(), any()) }
        assertEquals("synthetic phrase", exportedWithPassphrase)
    }

    @Test
    fun `a passphrase that failed to save doesn't turn automatic backups on plain`() {
        val failing = CompletableDeferred<Unit>()
        coEvery { passphrase.save(any()) } coAnswers {
            failing.await()
            throw IOException("disk full")
        }

        // Turned on while the save is still in flight.
        viewModel.setFolderBackupPassphrase("synthetic phrase".toCharArray())
        viewModel.setScheduledFolderBackupEnabled(true)
        failing.complete(Unit)
        awaitMessage()
        runBlocking { withTimeout(5_000) { viewModel.savingFolderBackupPassphrase.first { !it } } }

        assertEquals(UiText.Res(R.string.settings_folder_backup_passphrase_save_failed), viewModel.importExportMessage.value)
        coVerify(exactly = 0) { preferences.setScheduledFolderBackupEnabled(true) }
        verify(exactly = 0) { writer.writeBackup(any(), any()) }
    }

    @Test
    fun `a folder backup that failed to write says nothing`() {
        every { writer.writeBackup(any(), any()) } returns FolderBackupWriter.Result.Failure("no space")

        viewModel.backupToFolderNow()
        awaitMessage()

        assertEquals(emptyList<MascotMoment>(), heard)
    }

    @Test
    fun `back up now with a passphrase that can't be unlocked asks for it again and writes nothing`() {
        // writeBackup isn't stubbed: a write would fail the test.
        coEvery { passphrase.load() } throws FolderBackupPassphrase.LockedException(IllegalStateException("key gone"))

        viewModel.backupToFolderNow()
        awaitMessage()

        assertEquals(UiText.Res(R.string.settings_folder_backup_passphrase_locked_subtitle), viewModel.importExportMessage.value)
        assertEquals(emptyList<MascotMoment>(), heard)
    }

    @Test
    fun `saving the exported backup to a file says so once it's copied`() {
        every { context.contentResolver.openOutputStream(any<Uri>()) } returns ByteArrayOutputStream()
        viewModel.exportBackup()
        // Making the file isn't keeping it: only the copy the user chose counts.
        assertEquals(emptyList<MascotMoment>(), heard)

        viewModel.clearImportExportMessage()
        viewModel.saveBackupToFile(mockk(), backupFile.path)
        awaitMessage()

        assertHeard(listOf(MascotMoment.BackupSaved))
    }

    @Test
    fun `a file the system wouldn't open saves nothing and says nothing`() {
        every { context.contentResolver.openOutputStream(any<Uri>()) } returns null
        viewModel.exportBackup()

        viewModel.clearImportExportMessage()
        viewModel.saveBackupToFile(mockk(), backupFile.path)
        awaitMessage()

        assertEquals(emptyList<MascotMoment>(), heard)
    }

    @Test
    fun `restoring a backup says so once it's in`() {
        coEvery { importer.importBackup(any(), any()) } returns ImportResult.Success(3, 1, 0)

        viewModel.importBackup(mockk())

        assertEquals(listOf<MascotMoment>(MascotMoment.BackupRestored), heard)
    }

    @Test
    fun `a restore that failed says nothing`() {
        coEvery { importer.importBackup(any(), any()) } returns ImportResult.Error("Incompatible backup version")

        viewModel.importBackup(mockk())

        assertEquals(emptyList<MascotMoment>(), heard)
    }

    @Test
    fun `a restore that skipped rows it couldn't insert says nothing`() {
        coEvery { importer.importBackup(any(), any()) } returns ImportResult.Success(3, 1, 0, skippedRows = 2)

        viewModel.importBackup(mockk())

        assertEquals(emptyList<MascotMoment>(), heard)
    }

    @Test
    fun `a restore that couldn't bring back some receipts says nothing`() {
        coEvery { importer.importBackup(any(), any()) } returns ImportResult.Success(3, 1, 0, skippedReceipts = 1)

        viewModel.importBackup(mockk())

        assertEquals(emptyList<MascotMoment>(), heard)
    }

    @Test
    fun `a restore that only skipped duplicates still says so`() {
        coEvery { importer.importBackup(any(), any()) } returns ImportResult.Success(3, 1, 5)

        viewModel.importBackup(mockk())

        assertEquals(listOf<MascotMoment>(MascotMoment.BackupRestored), heard)
    }
}
