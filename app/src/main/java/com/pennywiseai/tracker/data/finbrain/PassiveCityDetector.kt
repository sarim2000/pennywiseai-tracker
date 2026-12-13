package com.pennywiseai.tracker.data.finbrain

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.pennywiseai.tracker.domain.finbrain.WorldCityEntry
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

data class DetectedCityResult(
    val city: String,
    val country: String,
    val matchedEntry: WorldCityEntry?,
    val usedOnlineGeocoder: Boolean
)

/**
 * Passively reads last-known device location ONLY if location permission was ALREADY granted
 * elsewhere in PennyWise. Never requests location permission and never runs in Demo Mode.
 */
@Singleton
class PassiveCityDetector @Inject constructor(
    @ApplicationContext private val context: Context,
    private val worldCityRepository: WorldCityRepository,
    private val cityCostIndexProvider: CityCostIndexProvider
) {

    fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    @SuppressLint("MissingPermission")
    suspend fun detectCityIfPermitted(allowOnlineGeocoder: Boolean): DetectedCityResult? = withContext(Dispatchers.IO) {
        if (!hasLocationPermission()) return@withContext null
        val location = getBestLastKnownLocation() ?: return@withContext null

        if (allowOnlineGeocoder && cityCostIndexProvider.hasInternetConnection() && Geocoder.isPresent()) {
            val address = reverseGeocode(location.latitude, location.longitude)
            val city = address?.locality ?: address?.subAdminArea ?: address?.adminArea
            val country = address?.countryName
            if (!city.isNullOrBlank() && !country.isNullOrBlank()) {
                val matched = worldCityRepository.findExactOrBest(city, country)
                return@withContext DetectedCityResult(
                    city = matched?.city ?: city,
                    country = matched?.country ?: country,
                    matchedEntry = matched,
                    usedOnlineGeocoder = true
                )
            }
        }

        val nearest = worldCityRepository.findNearest(location.latitude, location.longitude, maxDistanceKm = 75.0)
            ?: return@withContext null
        DetectedCityResult(
            city = nearest.city,
            country = nearest.country,
            matchedEntry = nearest,
            usedOnlineGeocoder = false
        )
    }

    @SuppressLint("MissingPermission")
    private fun getBestLastKnownLocation(): Location? {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        var best: Location? = null
        val providers = try {
            lm.getProviders(true)
        } catch (_: SecurityException) {
            return null
        }
        for (provider in providers) {
            val loc = try {
                lm.getLastKnownLocation(provider)
            } catch (_: SecurityException) {
                null
            } ?: continue
            if (best == null || loc.time > best.time) {
                best = loc
            }
        }
        return best
    }

    @Suppress("DEPRECATION")
    private suspend fun reverseGeocode(lat: Double, lng: Double): Address? = withTimeoutOrNull(4_000L) {
        val geocoder = Geocoder(context, Locale.ENGLISH)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            suspendCancellableCoroutine { cont ->
                try {
                    geocoder.getFromLocation(lat, lng, 1, object : Geocoder.GeocodeListener {
                        override fun onGeocode(addresses: MutableList<Address>) {
                            if (cont.isActive) cont.resume(addresses.firstOrNull())
                        }

                        override fun onError(errorMessage: String?) {
                            if (cont.isActive) cont.resume(null)
                        }
                    })
                } catch (_: Exception) {
                    if (cont.isActive) cont.resume(null)
                }
            }
        } else {
            try {
                geocoder.getFromLocation(lat, lng, 1)?.firstOrNull()
            } catch (_: Exception) {
                null
            }
        }
    }
}
