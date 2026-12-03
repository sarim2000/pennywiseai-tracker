package com.pennywiseai.tracker.data.preferences

import com.pennywiseai.tracker.domain.smsimport.SmsScanRecord
import kotlinx.coroutines.flow.Flow

/**
 * The SMS scan window and what the last scan covered. Backed by the single user_preferences
 * DataStore through [UserPreferencesRepository]; keys and defaults are pinned by the
 * UserPreferences golden tests.
 */
interface ScanPreferences {
    val smsScanMonths: Flow<Int>
    val smsScanAllTime: Flow<Boolean>
    val smsScanUseCustomDate: Flow<Boolean>
    val smsScanCustomDate: Flow<Long?>

    /** Book an SMS ATM withdrawal as a transfer to the Cash wallet (#1062). Default off. */
    val atmCashToWallet: Flow<Boolean>

    suspend fun getSmsScanMonths(): Int
    suspend fun getSmsScanAllTime(): Boolean
    suspend fun getSmsScanUseCustomDate(): Boolean
    suspend fun getSmsScanCustomDate(): Long?

    suspend fun updateSmsScanMonths(months: Int)
    suspend fun updateSmsScanAllTime(allTime: Boolean)
    suspend fun updateSmsScanUseCustomDate(useCustomDate: Boolean)
    suspend fun updateSmsScanCustomDate(dateMillis: Long)

    fun getLastScanTimestamp(): Flow<Long?>
    fun getLastScanPeriod(): Flow<Int?>

    suspend fun setLastScanTimestamp(timestamp: Long)
    suspend fun setLastScanPeriod(period: Int)

    /**
     * How the latest scan went, for the SMS check-up. Device-only, and separate from
     * [getLastScanTimestamp], the incremental-scan cursor, which only a success moves.
     * A record that may not replace the stored one ([SmsScanRecord.mayReplace]) is dropped.
     */
    val lastScanRecord: Flow<SmsScanRecord?>
    suspend fun setLastScanRecord(record: SmsScanRecord)

    /** When the live SMS receiver last got a message, in epoch ms. Device-only. */
    val lastLiveSmsAt: Flow<Long?>
    suspend fun setLastLiveSmsAt(millis: Long)

    /**
     * Dismiss the SMS app's alert for a bank SMS PennyWise has alerted on itself.
     * Needs notification access. Default off, and device-only: a restore can't turn it on.
     */
    val hideBankSmsAlerts: Flow<Boolean>
    suspend fun setHideBankSmsAlerts(enabled: Boolean)
}
