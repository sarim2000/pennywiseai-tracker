package com.pennywiseai.tracker.presentation.settings

import android.content.Context
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.pennywiseai.tracker.data.manager.SmsScanManager
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.UnrecognizedSmsRepository
import com.pennywiseai.tracker.domain.security.SmsScanAuthCoordinator
import com.pennywiseai.tracker.domain.smsimport.LastScanStatus
import com.pennywiseai.tracker.domain.smsimport.SmsScanRecord
import com.pennywiseai.tracker.domain.smsimport.lastScanStatus
import com.pennywiseai.tracker.email.data.AccountConnectionCoordinator
import com.pennywiseai.tracker.email.data.EmailPreferencesStore
import com.pennywiseai.tracker.email.sync.EmailRescanWorker
import com.pennywiseai.tracker.email.sync.EmailSyncManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The scan side of Check-up (SMS and Email); permissions and notification state are read on screen. */
data class SmsCheckupState(
    val status: LastScanStatus,
    val record: SmsScanRecord?,
    val lastLiveSmsAt: Long?,
    val notImported: NotImported,
    val emailTrackingEnabled: Boolean = false,
    val emailConnected: Boolean = false,
    val emailStatus: LastScanStatus = LastScanStatus.NEVER,
    val emailRecord: SmsScanRecord? = null,
    val lastLiveEmailAt: Long? = null,
)

/** What the Not imported card says. */
sealed interface NotImported {
    /** Messages in an unknown format the Unrecognized SMS or Email list still shows. */
    data class Waiting(val count: Int) : NotImported

    /**
     * The list is empty, but the last scan did find unknown formats: ones already dealt
     * with, or past the list's 30 days. Saying "every message was read" would be false.
     */
    data object NoneWaiting : NotImported

    /** The list is empty and the last scan found no unknown formats. */
    data object AllRead : NotImported
}

/**
 * [waiting] is what the Unrecognized SMS or Email list shows; [lastScan] and [lastEmailScan]
 * are what the latest scans counted, which also include messages dismissed, added, or aged out.
 */
fun notImported(
    waiting: Int,
    lastScan: SmsScanRecord?,
    lastEmailScan: SmsScanRecord? = null
): NotImported = when {
    waiting > 0 -> NotImported.Waiting(waiting)
    (lastScan?.counts?.unrecognised ?: 0) > 0 || (lastEmailScan?.counts?.unrecognised ?: 0) > 0 ->
        NotImported.NoneWaiting
    else -> NotImported.AllRead
}

@HiltViewModel
class SmsCheckupViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val userPreferencesRepository: UserPreferencesRepository,
    unrecognizedSmsRepository: UnrecognizedSmsRepository,
    private val smsScanManager: SmsScanManager,
    private val smsScanAuthCoordinator: SmsScanAuthCoordinator,
    accountConnectionCoordinator: AccountConnectionCoordinator,
    emailPreferencesStore: EmailPreferencesStore,
    emailSyncManager: EmailSyncManager
) : ViewModel() {

    private data class SmsPart(
        val record: SmsScanRecord?,
        val lastLiveSmsAt: Long?,
        val waiting: Int,
        val running: Boolean
    )

    private data class EmailPart(
        val trackingEnabled: Boolean,
        val connected: Boolean,
        val record: SmsScanRecord?,
        val lastLiveEmailAt: Long?,
        val running: Boolean
    )

    private val workManager by lazy { WorkManager.getInstance(context) }

    private val smsPartFlow = combine(
        userPreferencesRepository.lastScanRecord,
        userPreferencesRepository.lastLiveSmsAt,
        unrecognizedSmsRepository.getVisibleCount(),
        smsScanManager.isScanRunning()
    ) { record, lastLiveSmsAt, waiting, running ->
        SmsPart(record, lastLiveSmsAt, waiting, running)
    }

    private val emailConnectedFlow = combine(
        accountConnectionCoordinator.activeConnectionFlow,
        emailPreferencesStore.bridgeConfigFlow
    ) { conn, bridge ->
        (conn.isOAuthConnected && conn.hasGmailScope) ||
            conn.isImapConnected ||
            bridge.baseUrl.isNotBlank()
    }

    private val emailRunningFlow = combine(
        workManager.getWorkInfosForUniqueWorkFlow(EmailRescanWorker.WORK_NAME)
            .map { infos -> infos.any { !it.state.isFinished } },
        emailSyncManager.isSyncing
    ) { workerActive, managerActive ->
        workerActive || managerActive
    }

    private val emailPartFlow = combine(
        emailPreferencesStore.emailTrackingEnabledFlow,
        emailConnectedFlow,
        emailPreferencesStore.lastEmailScanRecordFlow,
        emailPreferencesStore.lastLiveEmailAtFlow,
        emailRunningFlow
    ) { trackingEnabled, connected, record, lastLiveEmailAt, running ->
        EmailPart(trackingEnabled, connected, record, lastLiveEmailAt, running)
    }

    /** Null until every source has answered. */
    val state: StateFlow<SmsCheckupState?> = combine(smsPartFlow, emailPartFlow) { sms, email ->
        SmsCheckupState(
            status = lastScanStatus(sms.record, sms.running),
            record = sms.record,
            lastLiveSmsAt = sms.lastLiveSmsAt,
            notImported = notImported(sms.waiting, sms.record, email.record),
            emailTrackingEnabled = email.trackingEnabled,
            emailConnected = email.connected,
            emailStatus = lastScanStatus(email.record, email.running),
            emailRecord = email.record,
            lastLiveEmailAt = email.lastLiveEmailAt
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Re-reads the whole SMS scan window: adds what was missed, keeps every edit. */
    fun rescan() = smsScanManager.startSmsLoggingScan(rescanAll = true)

    fun rescanWithAuth(activity: FragmentActivity?) {
        viewModelScope.launch {
            smsScanAuthCoordinator.scanWithAuth(
                activity = activity,
                scope = viewModelScope,
                rescanAll = true
            )
        }
    }

    /** Runs an incremental email sync for new bank emails. */
    fun scanEmailIncremental() {
        val request = OneTimeWorkRequestBuilder<EmailRescanWorker>()
            .setInputData(workDataOf(EmailRescanWorker.KEY_MODE to EmailRescanWorker.MODE_INCREMENTAL_SYNC))
            .addTag(EmailRescanWorker.WORK_NAME)
            .build()
        workManager.enqueueUniqueWork(
            EmailRescanWorker.WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    /** Access came back: catch up on what arrived while it was off. */
    fun onSmsAccessGranted() = smsScanManager.startSmsLoggingScan()
}
