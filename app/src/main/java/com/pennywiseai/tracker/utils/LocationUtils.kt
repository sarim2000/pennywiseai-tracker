package com.pennywiseai.tracker.utils

import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

object LocationUtils {

    const val DEFAULT_RADIUS_METERS = 200.0
    private const val EARTH_RADIUS_METERS = 6_371_000.0

    private val COORD_PATTERN = Pattern.compile("([-+]?\\d{1,2}(?:\\.\\d+)?)[,\\s]+([-+]?\\d{1,3}(?:\\.\\d+)?)")
    private val MAPS_AT_PATTERN = Pattern.compile("@([-+]?\\d{1,2}(?:\\.\\d+)?),([-+]?\\d{1,3}(?:\\.\\d+)?)")
    private val MAPS_Q_PATTERN = Pattern.compile("[?&]q=([-+]?\\d{1,2}(?:\\.\\d+)?),([-+]?\\d{1,3}(?:\\.\\d+)?)")
    private val PROTOBUF_PATTERN = Pattern.compile("!3d([-+]?\\d{1,2}(?:\\.\\d+)?)[!&]4d([-+]?\\d{1,3}(?:\\.\\d+)?)")
    private val SEARCH_PATH_PATTERN = Pattern.compile("search/([-+]?\\d{1,2}(?:\\.\\d+)?)[,+]+([-+]?\\d{1,3}(?:\\.\\d+)?)")
    private val LL_PATTERN = Pattern.compile("[?&](?:ll|center|destination)=([-+]?\\d{1,2}(?:\\.\\d+)?)[,%2C]+([-+]?\\d{1,3}(?:\\.\\d+)?)")
    private val OSM_PATTERN = Pattern.compile("#map=\\d+/([-+]?\\d{1,2}(?:\\.\\d+)?)/([-+]?\\d{1,3}(?:\\.\\d+)?)")

    /**
     * Parses a string input (e.g. "12.9716, 77.5946", a Google Maps link, or OSM link)
     * into a Pair of (latitude, longitude), or null if invalid.
     */
    fun parseCoordinates(input: String): Pair<Double, Double>? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null

        // 1. Google Maps /maps/@lat,lng
        val atMatcher = MAPS_AT_PATTERN.matcher(trimmed)
        if (atMatcher.find()) {
            val lat = atMatcher.group(1)?.toDoubleOrNull()
            val lng = atMatcher.group(2)?.toDoubleOrNull()
            if (isValid(lat, lng)) return lat!! to lng!!
        }

        // 2. Google Maps ?q=lat,lng
        val qMatcher = MAPS_Q_PATTERN.matcher(trimmed)
        if (qMatcher.find()) {
            val lat = qMatcher.group(1)?.toDoubleOrNull()
            val lng = qMatcher.group(2)?.toDoubleOrNull()
            if (isValid(lat, lng)) return lat!! to lng!!
        }

        // 3. Protobuf coordinates !3dlat!4dlng
        val protoMatcher = PROTOBUF_PATTERN.matcher(trimmed)
        if (protoMatcher.find()) {
            val lat = protoMatcher.group(1)?.toDoubleOrNull()
            val lng = protoMatcher.group(2)?.toDoubleOrNull()
            if (isValid(lat, lng)) return lat!! to lng!!
        }

        // 4. Search path /search/lat,lng
        val searchMatcher = SEARCH_PATH_PATTERN.matcher(trimmed)
        if (searchMatcher.find()) {
            val lat = searchMatcher.group(1)?.toDoubleOrNull()
            val lng = searchMatcher.group(2)?.toDoubleOrNull()
            if (isValid(lat, lng)) return lat!! to lng!!
        }

        // 5. LL / Center / Destination params
        val llMatcher = LL_PATTERN.matcher(trimmed)
        if (llMatcher.find()) {
            val lat = llMatcher.group(1)?.toDoubleOrNull()
            val lng = llMatcher.group(2)?.toDoubleOrNull()
            if (isValid(lat, lng)) return lat!! to lng!!
        }

        // 6. OpenStreetMap #map=zoom/lat/lng
        val osmMatcher = OSM_PATTERN.matcher(trimmed)
        if (osmMatcher.find()) {
            val lat = osmMatcher.group(1)?.toDoubleOrNull()
            val lng = osmMatcher.group(2)?.toDoubleOrNull()
            if (isValid(lat, lng)) return lat!! to lng!!
        }

        // 7. Raw "lat, lng" or "lat lng" (ONLY if input is not a URL)
        if (!isUrl(trimmed)) {
            val coordMatcher = COORD_PATTERN.matcher(trimmed)
            if (coordMatcher.find()) {
                val lat = coordMatcher.group(1)?.toDoubleOrNull()
                val lng = coordMatcher.group(2)?.toDoubleOrNull()
                if (isValid(lat, lng)) return lat!! to lng!!
            }
        }

        return null
    }

    fun isUrl(input: String): Boolean {
        val trimmed = input.trim()
        return trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) ||
                trimmed.contains("goo.gl", ignoreCase = true) ||
                trimmed.contains("g.co", ignoreCase = true) ||
                trimmed.contains("maps.app", ignoreCase = true) ||
                trimmed.contains("maps.", ignoreCase = true) ||
                trimmed.contains("openstreetmap.org", ignoreCase = true)
    }

    fun isValid(lat: Double?, lng: Double?): Boolean {
        if (lat == null || lng == null) return false
        return lat >= -90.0 && lat <= 90.0 && lng >= -180.0 && lng <= 180.0
    }

    /**
     * Parses a location condition string: "lat,lng,radiusMeters" or "lat,lng" or a Maps/OSM link.
     * Defaults radius to [DEFAULT_RADIUS_METERS] if not specified.
     */
    fun parseLocationCondition(input: String): Triple<Double, Double, Double>? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        // Check explicit "lat, lng, radius" format first
        val commaParts = trimmed.split(",").map { it.trim() }
        if (commaParts.size == 3) {
            val lat = commaParts[0].toDoubleOrNull()
            val lng = commaParts[1].toDoubleOrNull()
            val radius = commaParts[2].toDoubleOrNull()
            if (isValid(lat, lng) && radius != null && radius > 0.0) {
                return Triple(lat!!, lng!!, radius)
            }
        }
        // Fallback: support "url|radius" or plain coordinates/URL with default radius
        val pipeParts = trimmed.split("|").map { it.trim() }
        if (pipeParts.size == 2) {
            val coords = parseCoordinates(pipeParts[0])
            val radius = pipeParts[1].toDoubleOrNull()
            if (coords != null && radius != null && radius > 0.0) {
                return Triple(coords.first, coords.second, radius)
            }
        }
        val coords = parseCoordinates(trimmed) ?: return null
        return Triple(coords.first, coords.second, DEFAULT_RADIUS_METERS)
    }

    fun formatCoordinates(lat: Double, lng: Double): String =
        String.format(Locale.US, "%.5f,%.5f", lat, lng)

    fun formatLocationCondition(lat: Double, lng: Double, radiusMeters: Double): String =
        String.format(Locale.US, "%.5f,%.5f,%.0f", lat, lng, radiusMeters)

    /** Haversine distance in meters between two WGS84 coordinates. */
    fun distanceMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val a = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLng / 2).pow(2)
        val c = 2 * atan2(sqrt(a), sqrt(1 - a))
        return EARTH_RADIUS_METERS * c
    }
}
