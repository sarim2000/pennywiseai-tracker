package com.pennywiseai.tracker.data.finbrain

import android.content.Context
import com.pennywiseai.tracker.domain.finbrain.CityTier
import com.pennywiseai.tracker.domain.finbrain.WorldCityEntry
import com.pennywiseai.tracker.domain.finbrain.WorldCityMatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
private data class RawWorldCityDto(
    @SerialName("c") val city: String,
    @SerialName("co") val country: String,
    @SerialName("t") val tier: Int,
    @SerialName("a") val aliases: List<String> = emptyList(),
    @SerialName("lat") val lat: Double? = null,
    @SerialName("lng") val lng: Double? = null,
    @SerialName("coli") val coli: Double? = null,
    @SerialName("ri") val rentIndex: Double? = null
)

@Singleton
class WorldCityRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val loadMutex = Mutex()
    @Volatile
    private var cachedCities: List<WorldCityEntry>? = null

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    suspend fun getAllCities(): List<WorldCityEntry> {
        cachedCities?.let { return it }
        return loadMutex.withLock {
            cachedCities?.let { return@withLock it }
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    context.assets.open(ASSET_FILE).bufferedReader().use { reader ->
                        val raw = json.decodeFromString<List<RawWorldCityDto>>(reader.readText())
                        raw.map { dto ->
                            WorldCityEntry(
                                city = dto.city,
                                country = dto.country,
                                tier = CityTier.fromLevel(dto.tier),
                                aliases = dto.aliases,
                                lat = dto.lat,
                                lng = dto.lng,
                                costOfLivingIndex = dto.coli,
                                rentIndex = dto.rentIndex
                            )
                        }
                    }
                }.getOrDefault(emptyList())
            }
            cachedCities = loaded
            loaded
        }
    }

    suspend fun search(query: String, limit: Int = 8): List<WorldCityEntry> {
        return WorldCityMatcher.search(getAllCities(), query, limit)
    }

    suspend fun findExactOrBest(cityName: String, countryName: String? = null): WorldCityEntry? {
        return WorldCityMatcher.findExactOrBest(getAllCities(), cityName, countryName)
    }

    suspend fun findNearest(lat: Double, lng: Double, maxDistanceKm: Double = 75.0): WorldCityEntry? {
        return WorldCityMatcher.findNearestByCoordinates(getAllCities(), lat, lng, maxDistanceKm)
    }

    companion object {
        private const val ASSET_FILE = "world_cities_tiers.json"
    }
}
