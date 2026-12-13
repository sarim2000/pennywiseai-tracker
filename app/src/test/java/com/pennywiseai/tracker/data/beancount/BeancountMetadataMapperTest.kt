package com.pennywiseai.tracker.data.beancount

import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class BeancountMetadataMapperTest {

    private val sampleDate = LocalDate.of(2026, 11, 20)

    @Test
    fun testNormalizeVariousTimeAndDateTimeFormats() {
        // 1. Time only (24h)
        val m1 = mapOf("time" to "14:35:10")
        val n1 = BeancountMetadataMapper.normalize(m1, sampleDate)
        assertEquals(LocalTime.of(14, 35, 10), n1.parsedTime)

        // 2. 12h AM/PM
        val m2 = mapOf("time_stamp" to "02:45 PM")
        val n2 = BeancountMetadataMapper.normalize(m2, sampleDate)
        assertEquals(LocalTime.of(14, 45, 0), n2.parsedTime)

        // 3. ISO Local DateTime
        val m3 = mapOf("datetime" to "2026-11-20T09:15:30")
        val n3 = BeancountMetadataMapper.normalize(m3, sampleDate)
        assertEquals(LocalTime.of(9, 15, 30), n3.parsedTime)
        assertEquals(sampleDate, n3.parsedDate)

        // 4. ISO Offset DateTime
        val m4 = mapOf("created_at" to "2026-11-20T18:20:00+05:30")
        val n4 = BeancountMetadataMapper.normalize(m4, sampleDate)
        assertEquals(LocalTime.of(18, 20, 0), n4.parsedTime)

        // 5. Epoch timestamp in seconds (e.g. 1763640000)
        val m5 = mapOf("timestamp" to "1763640000")
        val n5 = BeancountMetadataMapper.normalize(m5, sampleDate)
        assertNotNull(n5.parsedTime)

        // 6. Missing time -> defaults to NOON (12:00:00)
        val m6 = emptyMap<String, String>()
        val n6 = BeancountMetadataMapper.normalize(m6, sampleDate)
        assertEquals(LocalTime.NOON, n6.parsedTime)
    }

    @Test
    fun testNormalizeNoteAliases() {
        val m1 = mapOf("note" to "My lunch note")
        val n1 = BeancountMetadataMapper.normalize(m1, sampleDate)
        assertEquals("My lunch note", n1.note)

        val m2 = mapOf("description" to "Grocery trip")
        val n2 = BeancountMetadataMapper.normalize(m2, sampleDate)
        assertEquals("Grocery trip", n2.note)

        val m3 = mapOf("memo" to "Office equipment")
        val n3 = BeancountMetadataMapper.normalize(m3, sampleDate)
        assertEquals("Office equipment", n3.note)
    }

    @Test
    fun testNormalizeReferenceAndSmsAliases() {
        val m = mapOf(
            "utr" to "123456789012",
            "sender" to "VM-HDFCBK",
            "message" to "Debited INR 500"
        )
        val n = BeancountMetadataMapper.normalize(m, sampleDate)
        assertEquals("123456789012", n.reference)
        assertEquals("VM-HDFCBK", n.smsSender)
        assertEquals("Debited INR 500", n.smsBody)
    }

    @Test
    fun testNormalizeStatusAndClassification() {
        val m1 = mapOf(
            "status" to "recurring",
            "classification" to "business"
        )
        val n1 = BeancountMetadataMapper.normalize(m1, sampleDate)
        assertTrue(n1.isRecurring)
        assertEquals(ProfileEntity.BUSINESS_ID, n1.profileId)

        val m2 = mapOf(
            "is_recurring" to "false",
            "profile" to "personal"
        )
        val n2 = BeancountMetadataMapper.normalize(m2, sampleDate)
        assertFalse(n2.isRecurring)
        assertEquals(ProfileEntity.PERSONAL_ID, n2.profileId)
    }

    @Test
    fun testUnrecognizedMetadataAppendedToFinalDescription() {
        val m = mapOf(
            "note" to "Flight ticket",
            "airline" to "IndiGo",
            "pnr" to "ABC123XYZ",
            "time" to "10:00:00"
        )
        val n = BeancountMetadataMapper.normalize(m, sampleDate)
        assertEquals("Flight ticket", n.note)
        val desc = n.finalDescription
        requireNotNull(desc)
        assertTrue(desc.startsWith("Flight ticket\n["))
        assertTrue(desc.contains("airline: IndiGo"))
        assertTrue(desc.contains("pnr: ABC123XYZ"))
        // Recognized key 'time' must not be in the unmapped section
        assertFalse(desc.contains("time:"))
    }

    @Test
    fun testCombinedLocationParsing() {
        val m = mapOf("geo" to "18.5204, 73.8567")
        val n = BeancountMetadataMapper.normalize(m, sampleDate)
        assertEquals(18.5204, n.latitude!!, 0.0001)
        assertEquals(73.8567, n.longitude!!, 0.0001)
    }

    @Test
    fun testLinksMetadataNotAddedToFinalDescription() {
        val m = mapOf(
            "note" to "Split dinner",
            "links" to "pw-abc12345:62.00 | pw-def67890:3333.00",
            "time" to "10:00:00"
        )
        val n = BeancountMetadataMapper.normalize(m, sampleDate)
        assertEquals("Split dinner", n.finalDescription)
        assertFalse(n.finalDescription?.contains("links") == true)
        assertFalse(n.finalDescription?.contains("pw-") == true)
    }
}
