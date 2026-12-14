package com.pennywiseai.tracker.domain.security

import androidx.fragment.app.FragmentActivity
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.manager.SmsScanManager
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coordinates one-time device authentication before triggering an SMS scan from
 * screens that don't own a dedicated [com.pennywiseai.tracker.presentation.home.HomeViewModel].
 */
@Singleton
class SmsScanAuthCoordinator @Inject constructor(
    private val userPreferencesRepository: UserPreferencesRepository,
    private val smsScanManager: SmsScanManager,
    private val appAuthManager: AppAuthManager
) {
    /** Starts an SMS scan after ensuring initial SMS scan auth has been completed. */
    suspend fun scanWithAuth(
        activity: FragmentActivity?,
        scope: CoroutineScope,
        rescanAll: Boolean = true
    ) {
        if (userPreferencesRepository.getHasCompletedSmsScanAuth() || activity == null) {
            smsScanManager.startSmsLoggingScan(rescanAll = rescanAll)
            return
        }
        appAuthManager.authenticate(
            activity = activity,
            title = activity.getString(R.string.sms_scan_auth_title),
            subtitle = activity.getString(R.string.sms_scan_auth_subtitle),
            onSuccess = {
                scope.launch {
                    userPreferencesRepository.setHasCompletedSmsScanAuth(true)
                    smsScanManager.startSmsLoggingScan(rescanAll = rescanAll)
                }
            },
            onNoScreenLock = {
                scope.launch {
                    userPreferencesRepository.setHasCompletedSmsScanAuth(true)
                    smsScanManager.startSmsLoggingScan(rescanAll = rescanAll)
                }
            }
        )
    }
}
