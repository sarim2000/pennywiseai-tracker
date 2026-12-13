package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.dao.FreezePeriodDao
import com.pennywiseai.tracker.data.database.entity.FreezePeriodEntity
import com.pennywiseai.tracker.data.demo.DemoDataStore
import com.pennywiseai.tracker.data.demo.DemoModeManager
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest

@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
open class FreezePeriodRepository @Inject constructor(
    private val freezePeriodDao: FreezePeriodDao,
    private val demoModeManager: DemoModeManager? = null,
    private val demoDataStore: DemoDataStore? = null
) {
    private fun <T> withDemoBranch(
        demoFlow: () -> Flow<T>,
        realFlow: () -> Flow<T>
    ): Flow<T> {
        val dmm = demoModeManager ?: return realFlow()
        return dmm.isDemoModeActive.flatMapLatest { isDemo ->
            if (isDemo && demoDataStore != null) demoFlow() else realFlow()
        }
    }

    fun observeAll(): Flow<List<FreezePeriodEntity>> = withDemoBranch(
        demoFlow = { demoDataStore!!.freezePeriods },
        realFlow = { freezePeriodDao.observeAll() }
    )

    suspend fun getAll(): List<FreezePeriodEntity> {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.freezePeriods.value
        }
        return freezePeriodDao.getAllSync()
    }

    suspend fun getEnabledPeriods(bypassDemo: Boolean = false): List<FreezePeriodEntity> {
        if (!bypassDemo && demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.freezePeriods.value.filter { it.isEnabled }
        }
        return freezePeriodDao.getEnabledSync()
    }

    suspend fun addPeriod(
        label: String,
        startDateTime: LocalDateTime,
        endDateTime: LocalDateTime,
        isEnabled: Boolean = true
    ): Long {
        require(!endDateTime.isBefore(startDateTime)) {
            "End time must be at or after start time"
        }
        val now = LocalDateTime.now()
        val entity = FreezePeriodEntity(
            label = label.trim(),
            startDateTime = startDateTime,
            endDateTime = endDateTime,
            isEnabled = isEnabled,
            createdAt = now,
            updatedAt = now
        )
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.addFreezePeriod(entity)
        }
        return freezePeriodDao.insert(entity)
    }

    suspend fun updatePeriod(period: FreezePeriodEntity) {
        require(!period.endDateTime.isBefore(period.startDateTime)) {
            "End time must be at or after start time"
        }
        val updated = period.copy(
            label = period.label.trim(),
            updatedAt = LocalDateTime.now()
        )
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            demoDataStore.updateFreezePeriod(updated)
            return
        }
        freezePeriodDao.update(updated)
    }

    suspend fun setEnabled(id: Long, enabled: Boolean) {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            val current = demoDataStore.freezePeriods.value.firstOrNull { it.id == id } ?: return
            demoDataStore.updateFreezePeriod(current.copy(isEnabled = enabled, updatedAt = LocalDateTime.now()))
            return
        }
        val current = freezePeriodDao.getById(id) ?: return
        freezePeriodDao.update(current.copy(isEnabled = enabled, updatedAt = LocalDateTime.now()))
    }

    suspend fun deletePeriod(id: Long) {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            demoDataStore.deleteFreezePeriod(id)
            return
        }
        freezePeriodDao.deleteById(id)
    }

    open suspend fun isTimestampFrozen(dateTime: LocalDateTime, bypassDemo: Boolean = false): Boolean {
        if (!bypassDemo && demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.isTimestampFrozen(dateTime)
        }
        return freezePeriodDao.isTimestampFrozen(dateTime)
    }
}
