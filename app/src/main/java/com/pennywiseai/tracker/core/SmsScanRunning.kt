package com.pennywiseai.tracker.core

import kotlinx.coroutines.flow.Flow

/**
 * Whether an SMS scan is queued or running now.
 */
fun interface SmsScanRunning {
    fun isScanRunning(): Flow<Boolean>
}
