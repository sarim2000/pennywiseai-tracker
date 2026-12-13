package com.pennywiseai.tracker.data.repository

import android.content.Context
import com.pennywiseai.tracker.data.database.dao.TransactionLocationDao
import com.pennywiseai.tracker.data.database.entity.TransactionLocationEntity
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class TransactionLocationRepositoryTest {

    private val context = mockk<Context>(relaxed = true)
    private val dao = mockk<TransactionLocationDao>(relaxed = true)
    private val prefs = mockk<UserPreferencesRepository>(relaxed = true)

    private val repository = TransactionLocationRepository(context, dao, prefs)

    @Test
    fun saveLocationInsertsEntityWithCoordinates() = runTest {
        val slot = slot<TransactionLocationEntity>()
        coEvery { dao.insertLocation(capture(slot)) } returns 1L

        repository.saveLocation(123L, 37.7749, -122.4194, 5.0f)

        coVerify { dao.insertLocation(any()) }
        assertEquals(123L, slot.captured.transactionId)
        assertEquals(37.7749, slot.captured.latitude, 0.0001)
        assertEquals(-122.4194, slot.captured.longitude, 0.0001)
        assertEquals(5.0f, slot.captured.accuracy)
    }

    @Test
    fun captureAndSaveCurrentLocationSkipsWhenDisabled() = runTest {
        every { prefs.recordTransactionLocation } returns flowOf(false)

        repository.captureAndSaveCurrentLocation(456L)

        coVerify(exactly = 0) { dao.insertLocation(any()) }
    }

    @Test
    fun deleteLocationCallsDao() = runTest {
        repository.deleteLocation(789L)
        coVerify(exactly = 1) { dao.deleteLocationForTransaction(789L) }
    }

    @Test
    fun saveLocationCatchesExceptionWithoutCrashing() = runTest {
        coEvery { dao.insertLocation(any()) } throws android.database.sqlite.SQLiteConstraintException("FOREIGN KEY constraint failed")

        // Should not throw exception
        repository.saveLocation(999L, 37.7749, -122.4194, 5.0f)
    }

    @Test
    fun demoModeRoutesToDemoDataStore() = runTest {
        val demoDataStore = com.pennywiseai.tracker.data.demo.DemoDataStore()
        val demoModeManager = mockk<com.pennywiseai.tracker.data.demo.DemoModeManager>()
        every { demoModeManager.isDemoActive } returns true
        every { demoModeManager.isDemoModeActive } returns kotlinx.coroutines.flow.MutableStateFlow(true)

        val demoRepo = TransactionLocationRepository(context, dao, prefs, demoModeManager, demoDataStore)
        demoRepo.saveLocation(9001L, 12.34, 56.78)

        // Verify DAO was not called
        coVerify(exactly = 0) { dao.insertLocation(any()) }

        val location = demoRepo.getLocationForTransaction(9001L)
        org.junit.Assert.assertNotNull(location)
        assertEquals(12.34, location!!.latitude, 0.0001)
        assertEquals(56.78, location.longitude, 0.0001)
    }
}
