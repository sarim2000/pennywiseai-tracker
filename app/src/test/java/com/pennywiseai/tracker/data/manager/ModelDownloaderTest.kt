package com.pennywiseai.tracker.data.manager

import com.pennywiseai.tracker.data.repository.ModelRepository
import com.pennywiseai.tracker.data.repository.ModelState
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ModelDownloaderTest {
    @get:Rule val folder = TemporaryFolder()

    private val repository = mockk<ModelRepository>(relaxed = true)
    private val part by lazy { File(folder.root, "model.part") }

    private fun downloader(): ModelDownloader {
        every { repository.getModelFile() } returns File(folder.root, "model")
        return ModelDownloader(mockk(relaxed = true), repository, mockk(relaxed = true), CoroutineScope(Dispatchers.Unconfined))
    }

    @Test
    fun `a paused download keeps its file and can still be cancelled`() {
        val downloader = downloader()
        part.writeText("partial")

        assertTrue(downloader.pause())
        assertTrue(part.exists())

        downloader.cancel()
        assertFalse(part.exists())
        verify { repository.updateModelState(ModelState.NOT_DOWNLOADED) }
    }

    @Test
    fun `with nothing left to fetch there is nothing to pause or cancel`() {
        val downloader = downloader()

        assertFalse(downloader.pause())
        downloader.cancel()
        verify(exactly = 0) { repository.updateModelState(any()) }
    }
}
