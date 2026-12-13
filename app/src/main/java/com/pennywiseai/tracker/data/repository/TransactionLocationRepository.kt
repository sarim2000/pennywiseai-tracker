package com.pennywiseai.tracker.data.repository

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import com.pennywiseai.tracker.data.database.dao.TransactionLocationDao
import com.pennywiseai.tracker.data.database.entity.TransactionLocationEntity
import com.pennywiseai.tracker.data.demo.DemoDataStore
import com.pennywiseai.tracker.data.demo.DemoModeManager
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import android.util.Log

private const val TAG = "TxnLocationRepo"

@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class TransactionLocationRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val transactionLocationDao: TransactionLocationDao,
    private val userPreferencesRepository: UserPreferencesRepository,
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

    fun observeLocationForTransaction(transactionId: Long): Flow<TransactionLocationEntity?> = withDemoBranch(
        demoFlow = { demoDataStore!!.locations.map { it[transactionId] } },
        realFlow = { transactionLocationDao.getLocationForTransaction(transactionId) }
    )

    suspend fun getLocationForTransaction(transactionId: Long): TransactionLocationEntity? {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.locations.value[transactionId]
        }
        return transactionLocationDao.getLocationForTransactionSync(transactionId)
    }

    suspend fun saveLocation(transactionId: Long, latitude: Double, longitude: Double, accuracy: Float? = null) {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            demoDataStore.setLocation(transactionId, latitude, longitude, accuracy)
            return
        }
        try {
            val entity = TransactionLocationEntity(
                transactionId = transactionId,
                latitude = latitude,
                longitude = longitude,
                accuracy = accuracy,
                createdAt = LocalDateTime.now()
            )
            transactionLocationDao.insertLocation(entity)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save transaction location for txId=$transactionId", e)
        }
    }

    suspend fun deleteLocation(transactionId: Long) {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            demoDataStore.removeLocation(transactionId)
            return
        }
        try {
            transactionLocationDao.deleteLocationForTransaction(transactionId)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to delete transaction location for txId=$transactionId", e)
        }
    }

    suspend fun getAllLocationsMap(): Map<Long, Pair<Double, Double>> {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.locations.value.mapValues { it.value.latitude to it.value.longitude }
        }
        return transactionLocationDao.getAllLocationsSync().associate { it.transactionId to (it.latitude to it.longitude) }
    }

    @SuppressLint("MissingPermission")
    fun getCurrentLocation(): Location? {
        val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        return getBestLastKnownLocation(locationManager)
    }

    /**
     * Best-effort acquisition of current/last-known location to record with a transaction.
     * Uses passive / fused / network / gps providers available through LocationManager.
     */
    @SuppressLint("MissingPermission")
    suspend fun captureAndSaveCurrentLocation(transactionId: Long) {
        val isEnabled = userPreferencesRepository.recordTransactionLocation.first()
        if (!isEnabled) return

        try {
            val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
            val location = getBestLastKnownLocation(locationManager) ?: return
            saveLocation(
                transactionId = transactionId,
                latitude = location.latitude,
                longitude = location.longitude,
                accuracy = if (location.hasAccuracy()) location.accuracy else null
            )
        } catch (_: SecurityException) {
            // Permission not granted or revoked
        } catch (_: Exception) {
            // Ignore failure in best-effort capture
        }
    }

    @SuppressLint("MissingPermission")
    private fun getBestLastKnownLocation(locationManager: LocationManager): Location? {
        val providers = locationManager.getProviders(true)
        var bestLocation: Location? = null
        for (provider in providers) {
            val l = try {
                locationManager.getLastKnownLocation(provider)
            } catch (_: SecurityException) {
                null
            } ?: continue
            if (bestLocation == null) {
                bestLocation = l
            } else {
                val isSignificantlyNewer = l.time > bestLocation.time + 60_000
                val isSignificantlyOlder = l.time < bestLocation.time - 60_000
                val isNewer = l.time > bestLocation.time

                if (isSignificantlyNewer) {
                    bestLocation = l
                } else if (!isSignificantlyOlder) {
                    val accuracyDelta = (if (l.hasAccuracy()) l.accuracy else Float.MAX_VALUE) -
                            (if (bestLocation.hasAccuracy()) bestLocation.accuracy else Float.MAX_VALUE)
                    if (accuracyDelta < 0 || (accuracyDelta == 0f && isNewer)) {
                        bestLocation = l
                    }
                }
            }
        }
        return bestLocation
    }
}
