package com.pennywiseai.tracker.data.manager

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsScanCatchUpTest {
    @Test
    fun aCatchUpIsDueOnFirstOpenAndAgainOnlyAfterTheGap() {
        assertTrue(SmsScanManager.catchUpDue(nowMillis = 1_000, lastMillis = null))
        assertFalse(SmsScanManager.catchUpDue(nowMillis = 60_000, lastMillis = 1_000))
        assertTrue(SmsScanManager.catchUpDue(nowMillis = 1_000 + 5 * 60_000, lastMillis = 1_000))
    }
}
