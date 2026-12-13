package com.pennywiseai.tracker.domain.finbrain

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class WorldCityEntry(
    val city: String,
    val country: String,
    val tier: CityTier,
    val aliases: List<String> = emptyList(),
    val lat: Double? = null,
    val lng: Double? = null,
    val costOfLivingIndex: Double? = null,
    val rentIndex: Double? = null
) {
    fun toCostSnapshot(): CityCostSnapshot = CityCostSnapshot(
        cityName = city,
        country = country,
        tier = tier,
        costOfLivingIndex = costOfLivingIndex,
        rentIndex = rentIndex,
        source = CityCostSource.BUNDLED
    )
}

object WorldCityMatcher {

    private const val EARTH_RADIUS_KM = 6_371.0

    fun search(
        cities: List<WorldCityEntry>,
        query: String,
        limit: Int = 8
    ): List<WorldCityEntry> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) {
            return cities.take(limit)
        }

        val scored = mutableListOf<Pair<Int, WorldCityEntry>>()
        for (entry in cities) {
            val cityLower = entry.city.lowercase()
            val countryLower = entry.country.lowercase()
            val aliasLowers = entry.aliases.map { it.lowercase() }

            val score = when {
                cityLower == q || aliasLowers.any { it == q } -> 0
                cityLower.startsWith(q) -> 1
                aliasLowers.any { it.startsWith(q) } -> 2
                cityLower.split(' ', '-').any { it.startsWith(q) } -> 3
                cityLower.contains(q) || aliasLowers.any { it.contains(q) } -> 4
                countryLower.startsWith(q) -> 5
                countryLower.contains(q) -> 6
                else -> continue
            }
            scored += score to entry
        }

        return scored
            .sortedWith(compareBy<Pair<Int, WorldCityEntry>> { it.first }.thenBy { it.second.city })
            .take(limit)
            .map { it.second }
    }

    fun findExactOrBest(
        cities: List<WorldCityEntry>,
        cityName: String,
        countryName: String? = null
    ): WorldCityEntry? {
        val qCity = cityName.trim().lowercase()
        if (qCity.isEmpty()) return null
        val qCountry = countryName?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

        val candidates = cities.filter { entry ->
            entry.city.equals(qCity, ignoreCase = true) ||
                entry.aliases.any { it.equals(qCity, ignoreCase = true) }
        }
        if (candidates.isNotEmpty()) {
            return if (qCountry != null) {
                candidates.firstOrNull { it.country.equals(qCountry, ignoreCase = true) } ?: candidates.first()
            } else {
                candidates.first()
            }
        }
        return search(cities, cityName, limit = 1).firstOrNull()
    }

    fun findNearestByCoordinates(
        cities: List<WorldCityEntry>,
        lat: Double,
        lng: Double,
        maxDistanceKm: Double = 75.0
    ): WorldCityEntry? {
        var best: WorldCityEntry? = null
        var bestDist = Double.MAX_VALUE
        for (entry in cities) {
            val cLat = entry.lat ?: continue
            val cLng = entry.lng ?: continue
            val dist = haversineKm(lat, lng, cLat, cLng)
            if (dist <= maxDistanceKm && dist < bestDist) {
                bestDist = dist
                best = entry
            }
        }
        return best
    }

    fun haversineKm(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val a = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLng / 2).pow(2)
        val c = 2 * atan2(sqrt(a), sqrt(1 - a))
        return EARTH_RADIUS_KM * c
    }
}
