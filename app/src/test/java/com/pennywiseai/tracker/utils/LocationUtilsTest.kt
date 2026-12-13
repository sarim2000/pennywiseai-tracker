package com.pennywiseai.tracker.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationUtilsTest {

    @Test
    fun parseCoordinates_rawCoordinates_success() {
        val result = LocationUtils.parseCoordinates("12.9716, 77.5946")
        assertNotNull(result)
        assertEquals(12.9716, result!!.first, 0.0001)
        assertEquals(77.5946, result.second, 0.0001)
    }

    @Test
    fun parseCoordinates_googleMapsAtUrl_success() {
        val result = LocationUtils.parseCoordinates("https://www.google.com/maps/@37.7749,-122.4194,15z")
        assertNotNull(result)
        assertEquals(37.7749, result!!.first, 0.0001)
        assertEquals(-122.4194, result.second, 0.0001)
    }

    @Test
    fun parseCoordinates_googleMapsQueryUrl_success() {
        val result = LocationUtils.parseCoordinates("https://maps.google.com/?q=28.6139,77.2090")
        assertNotNull(result)
        assertEquals(28.6139, result!!.first, 0.0001)
        assertEquals(77.2090, result.second, 0.0001)
    }

    @Test
    fun parseCoordinates_googleMapsProtobufUrl_success() {
        val result = LocationUtils.parseCoordinates("https://www.google.com/maps/place/Central+Park/!3d40.785091!4d-73.968285")
        assertNotNull(result)
        assertEquals(40.785091, result!!.first, 0.0001)
        assertEquals(-73.968285, result.second, 0.0001)
    }

    @Test
    fun parseCoordinates_osmUrl_success() {
        val result = LocationUtils.parseCoordinates("https://www.openstreetmap.org/#map=16/51.5074/-0.1278")
        assertNotNull(result)
        assertEquals(51.5074, result!!.first, 0.0001)
        assertEquals(-0.1278, result.second, 0.0001)
    }

    @Test
    fun parseCoordinates_shortUrlWithoutEmbeddedCoords_returnsNull() {
        assertNull(LocationUtils.parseCoordinates("https://maps.app.goo.gl/AbCd12Ef34"))
        assertNull(LocationUtils.parseCoordinates("https://goo.gl/maps/12345678"))
    }

    @Test
    fun parseCoordinates_invalidString_returnsNull() {
        assertNull(LocationUtils.parseCoordinates("Not a coordinate"))
        assertNull(LocationUtils.parseCoordinates(""))
        assertNull(LocationUtils.parseCoordinates("95.0, 190.0")) // Out of range
    }

    @Test
    fun isUrl_detectsUrlsCorrectly() {
        assertTrue(LocationUtils.isUrl("https://maps.app.goo.gl/abcd1234"))
        assertTrue(LocationUtils.isUrl("goo.gl/maps/123"))
        assertTrue(LocationUtils.isUrl("http://example.com"))
        assertFalse(LocationUtils.isUrl("12.9716, 77.5946"))
        assertFalse(LocationUtils.isUrl("Just a place name"))
    }

    @Test
    fun isValid_boundsValidation() {
        assertTrue(LocationUtils.isValid(0.0, 0.0))
        assertTrue(LocationUtils.isValid(90.0, 180.0))
        assertTrue(LocationUtils.isValid(-90.0, -180.0))
        assertFalse(LocationUtils.isValid(90.1, 0.0))
        assertFalse(LocationUtils.isValid(0.0, 180.1))
        assertFalse(LocationUtils.isValid(null, 0.0))
    }
}
