package com.pennywiseai.tracker.widget

import com.pennywiseai.tracker.domain.smsimport.SmsScanCounts
import com.pennywiseai.tracker.domain.smsimport.SmsScanRecord
import com.pennywiseai.tracker.domain.smsimport.SmsScanState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackingCheckupTest {

    private val clean = SmsScanRecord(SmsScanState.SUCCEEDED, startedAt = 1_000L, finishedAt = 2_000L, lastSucceededAt = 2_000L)
    private val failed = SmsScanRecord(SmsScanState.FAILED, startedAt = 3_000L, finishedAt = 4_000L, lastSucceededAt = 2_000L)
    private val failedSave = SmsScanRecord(
        SmsScanState.SUCCEEDED, startedAt = 3_000L, finishedAt = 4_000L,
        counts = SmsScanCounts(failed = 1), lastSucceededAt = 2_000L,
    )

    @Test
    fun `blockers match the in-app SMS check-up in priority order`() {
        assertEquals(TrackingHealth.SMS_ACCESS_OFF, trackingCheckup(false, true, failed, true, 5_000L).health)
        assertEquals(TrackingHealth.BACKGROUND_RESTRICTED, trackingCheckup(true, true, failed, true, 5_000L).health)
        assertEquals(TrackingHealth.MESSAGES_MAY_BE_MISSING, trackingCheckup(true, false, failed, true, 5_000L).health)
        assertEquals(TrackingHealth.MESSAGES_MAY_BE_MISSING, trackingCheckup(true, null, failedSave, false, 5_000L).health)
        assertEquals(TrackingHealth.SCANNING, trackingCheckup(true, false, clean, true, null).health)
        assertEquals(TrackingHealth.ON, trackingCheckup(true, false, clean, false, null).health)
        assertTrue(TrackingHealth.SMS_ACCESS_OFF.needsFix)
        assertFalse(TrackingHealth.ON.needsFix)
        assertFalse(TrackingHealth.SCANNING.needsFix)
    }

    @Test
    fun `last read picks the latest of a clean scan and a live SMS`() {
        assertEquals(2_000L, trackingCheckup(true, false, clean, false, lastLiveSmsAt = 1_500L).lastReadAt)
        assertEquals(9_000L, trackingCheckup(true, false, clean, false, lastLiveSmsAt = 9_000L).lastReadAt)
        assertEquals(9_000L, trackingCheckup(true, false, null, false, lastLiveSmsAt = 9_000L).lastReadAt)
        val never = trackingCheckup(true, false, null, false, lastLiveSmsAt = null)
        assertEquals(TrackingHealth.ON, never.health)
        assertNull(never.lastReadAt)
    }
}
