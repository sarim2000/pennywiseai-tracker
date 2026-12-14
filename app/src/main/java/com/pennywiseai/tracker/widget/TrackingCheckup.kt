package com.pennywiseai.tracker.widget

import com.pennywiseai.tracker.domain.smsimport.LastScanStatus
import com.pennywiseai.tracker.domain.smsimport.SmsScanRecord
import com.pennywiseai.tracker.domain.smsimport.lastScanStatus

/** Headline state for the Tracking check-up widget. */
enum class TrackingHealth(val needsFix: Boolean) {
    ON(false),
    SCANNING(false),
    SMS_ACCESS_OFF(true),
    BACKGROUND_RESTRICTED(true),
    MESSAGES_MAY_BE_MISSING(true),
}

/** What the widget displays: the health headline and the newest SMS read timestamp. */
data class TrackingCheckup(
    val health: TrackingHealth,
    val lastReadAt: Long?,
)

fun trackingCheckup(
    smsGranted: Boolean,
    backgroundRestricted: Boolean?,
    record: SmsScanRecord?,
    scanRunning: Boolean,
    lastLiveSmsAt: Long?,
): TrackingCheckup {
    val scanStatus = lastScanStatus(record, scanRunning)
    val health = when {
        !smsGranted -> TrackingHealth.SMS_ACCESS_OFF
        backgroundRestricted == true -> TrackingHealth.BACKGROUND_RESTRICTED
        scanStatus.needsAttention -> TrackingHealth.MESSAGES_MAY_BE_MISSING
        scanStatus == LastScanStatus.RUNNING -> TrackingHealth.SCANNING
        else -> TrackingHealth.ON
    }
    val lastReadAt = listOfNotNull(record?.lastSucceededAt, lastLiveSmsAt).maxOrNull()
    return TrackingCheckup(health, lastReadAt)
}
