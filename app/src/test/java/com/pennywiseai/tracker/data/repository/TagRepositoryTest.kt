package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.dao.TagDao
import com.pennywiseai.tracker.data.database.entity.TagEntity
import com.pennywiseai.tracker.data.database.entity.TransactionTagCrossRef
import com.pennywiseai.tracker.data.database.withTransaction
import io.mockk.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TagRepositoryTest {

    private val database = mockk<PennyWiseDatabase>()
    private val tagDao = mockk<TagDao>(relaxed = true)
    private val repository = TagRepository(database, tagDao)

    @Before
    fun setUp() {
        mockkStatic("com.pennywiseai.tracker.data.database.RoomCompatKt")
        coEvery { database.withTransaction(any<suspend () -> Any?>()) } coAnswers {
            secondArg<suspend () -> Any?>().invoke()
        }
    }

    @After
    fun tearDown() {
        unmockkStatic("com.pennywiseai.tracker.data.database.RoomCompatKt")
    }

    @Test
    fun setTagsForTransaction_bothNeedsAndWants_prunesWants() = runBlocking {
        val capturedRefs = slot<List<TransactionTagCrossRef>>()
        coEvery { tagDao.getTagByName("NEEDS") } returns TagEntity(id = 10, name = "NEEDS")
        coEvery { tagDao.getTagByName("WANTS") } returns TagEntity(id = 20, name = "WANTS")
        coEvery { tagDao.getTagByName("Trip") } returns TagEntity(id = 30, name = "Trip")
        coEvery { tagDao.insertCrossRefs(capture(capturedRefs)) } returns Unit

        repository.setTagsForTransaction(100L, listOf("NEEDS", "WANTS", "Trip"), bypassDemo = true)

        coVerify { tagDao.deleteCrossRefsForTransaction(100L) }
        coVerify { tagDao.insertCrossRefs(any()) }

        val insertedTagIds = capturedRefs.captured.map { it.tagId }
        assertTrue(insertedTagIds.contains(10L)) // NEEDS
        assertTrue(insertedTagIds.contains(30L)) // Trip
        assertTrue(!insertedTagIds.contains(20L)) // WANTS pruned!
    }

    @Test
    fun applyTagChanges_addingNeeds_removesWants() = runBlocking {
        coEvery { tagDao.getTagByName("NEEDS") } returns TagEntity(id = 10, name = "NEEDS")
        coEvery { tagDao.getTagByName("WANTS") } returns TagEntity(id = 20, name = "WANTS")
        coEvery { tagDao.insertCrossRef(any()) } returns 1L
        coEvery { tagDao.deleteCrossRef(100L, 20L) } returns 1

        val changed = repository.applyTagChanges(100L, add = listOf("NEEDS"), remove = emptyList())

        assertTrue(changed)
        coVerify { tagDao.insertCrossRef(TransactionTagCrossRef(100L, 10L)) }
        coVerify { tagDao.deleteCrossRef(100L, 20L) } // WANTS automatically deleted!
    }

    @Test
    fun applyTagChanges_addingWants_removesNeeds() = runBlocking {
        coEvery { tagDao.getTagByName("NEEDS") } returns TagEntity(id = 10, name = "NEEDS")
        coEvery { tagDao.getTagByName("WANTS") } returns TagEntity(id = 20, name = "WANTS")
        coEvery { tagDao.insertCrossRef(any()) } returns 1L
        coEvery { tagDao.deleteCrossRef(100L, 10L) } returns 1

        val changed = repository.applyTagChanges(100L, add = listOf("WANTS"), remove = emptyList())

        assertTrue(changed)
        coVerify { tagDao.insertCrossRef(TransactionTagCrossRef(100L, 20L)) }
        coVerify { tagDao.deleteCrossRef(100L, 10L) } // NEEDS automatically deleted!
    }
}
