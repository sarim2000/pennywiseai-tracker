package com.pennywiseai.tracker.data.manager

import android.content.Context
import android.os.Environment
import com.pennywiseai.tracker.core.Constants
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.ModelRepository
import com.pennywiseai.tracker.data.repository.ModelState
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files

class ModelDownloadAndRepositoryTest {

    private lateinit var tempDir: File
    private lateinit var context: Context
    private lateinit var modelRepository: ModelRepository
    private lateinit var modelDownloader: ModelDownloader

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("model-repo-test").toFile()
        context = mockk(relaxed = true) {
            every { getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) } returns tempDir
        }
        val prefs = mockk<UserPreferencesRepository>(relaxed = true)
        modelRepository = ModelRepository(context, prefs)
        modelDownloader = ModelDownloader(
            context = context,
            modelRepository = modelRepository,
            userPreferencesRepository = prefs,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        )
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `finalizeDownloadedModel succeeds without checksum check for valid model file`() = runBlocking {
        val model = Constants.ModelDownload.MODELS.first()
        val file = modelRepository.getModelFile(model)
        file.parentFile?.mkdirs()
        // 12 MB arbitrary bytes (no matching SHA-256 needed)
        RandomAccessFile(file, "rw").use { raf ->
            raf.setLength(12L * 1024L * 1024L)
        }

        assertTrue(modelRepository.isModelDownloaded(model))
        assertTrue(modelRepository.finalizeDownloadedModel(model))
        assertEquals(ModelState.READY, modelRepository.modelStates.value[model.id])
    }

    @Test
    fun `cancel preserves partial download for resume and creates paused marker`() {
        val model = Constants.ModelDownload.MODELS.first()
        val target = modelRepository.getModelFile(model)
        val part = File(target.path + ".part")
        val paused = File(part.path + ".paused")
        part.parentFile?.mkdirs()
        part.writeBytes(byteArrayOf(1, 2, 3, 4))

        modelDownloader.cancel(model.id)

        assertTrue("Partial download must stay for resume", part.exists())
        assertTrue("Paused marker prevents unwanted auto-resume", paused.exists())
        assertFalse("resumeIfInterrupted should skip user-paused downloads", modelDownloader.resumeIfInterrupted())
    }
}
