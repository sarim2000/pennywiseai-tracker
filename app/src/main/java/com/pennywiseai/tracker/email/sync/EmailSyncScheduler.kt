package com.pennywiseai.tracker.email.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.pennywiseai.tracker.email.data.EmailPreferencesStore
import com.pennywiseai.tracker.email.model.ConnectionMode
import com.pennywiseai.tracker.email.model.EmailSyncStrategy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class EmailSyncScheduler @Inject constructor(
    @ApplicationContext context: Context,
    private val preferencesStore: EmailPreferencesStore
) {
    private val workManager = WorkManager.getInstance(context)
    private val networkConstraints = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

    private val scheduleInputsFlow = combine(
        combine(preferencesStore.connectionModeFlow, preferencesStore.imapConfigFlow) { mode, imap ->
            mode != ConnectionMode.NONE || (imap.hasPassword && imap.email.isNotBlank())
        },
        preferencesStore.emailTrackingEnabledFlow,
        preferencesStore.syncStrategyFlow,
        preferencesStore.pollingIntervalMinutesFlow,
        preferencesStore.bridgeConfigFlow
    ) { hasAccount, trackingEnabled, strategy, intervalMin, bridge ->
        val hasSource = hasAccount ||
            (strategy == EmailSyncStrategy.EMAIL_BRIDGE && bridge.baseUrl.isNotBlank()) ||
            (strategy == EmailSyncStrategy.NTFY_WAKEUP && bridge.baseUrl.isNotBlank())
        val shouldPoll = trackingEnabled &&
            hasSource &&
            intervalMin >= MIN_WORKMANAGER_MINUTES &&
            (strategy == EmailSyncStrategy.DIRECT_POLLING || strategy == EmailSyncStrategy.EMAIL_BRIDGE)
        shouldPoll to intervalMin
    }.distinctUntilChanged()

    suspend fun observeSchedule() {
        scheduleInputsFlow.collect { (shouldPoll, intervalMin) ->
            applySchedule(shouldPoll, intervalMin)
        }
    }

    /** Ensures the periodic email sync schedule matches current preferences immediately (e.g., after boot). */
    suspend fun syncScheduleOnce() {
        val (shouldPoll, intervalMin) = scheduleInputsFlow.first()
        applySchedule(shouldPoll, intervalMin)
    }

    private fun applySchedule(shouldPoll: Boolean, intervalMin: Int) {
        if (shouldPoll) {
            val clamped = intervalMin.coerceAtLeast(MIN_WORKMANAGER_MINUTES).toLong()
            workManager.enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<EmailSyncWorker>(clamped, TimeUnit.MINUTES)
                    .setConstraints(networkConstraints)
                    .setInputData(workDataOf(EmailSyncWorker.KEY_REASON to "periodic"))
                    .build()
            )
        } else {
            workManager.cancelUniqueWork(PERIODIC_WORK_NAME)
        }
    }

    fun enqueueImmediateSync(reason: String, expedited: Boolean = false) {
        val builder = OneTimeWorkRequestBuilder<EmailSyncWorker>()
            .setConstraints(networkConstraints)
            .setInputData(workDataOf(EmailSyncWorker.KEY_REASON to reason))
        if (expedited) {
            builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        }
        workManager.enqueueUniqueWork(
            ONE_SHOT_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            builder.build()
        )
    }

    fun cancelAll() {
        workManager.cancelUniqueWork(PERIODIC_WORK_NAME)
        workManager.cancelUniqueWork(ONE_SHOT_WORK_NAME)
    }

    companion object {
        const val PERIODIC_WORK_NAME = "pennywise_email_periodic_sync"
        const val ONE_SHOT_WORK_NAME = "pennywise_email_immediate_sync"
        private const val MIN_WORKMANAGER_MINUTES = 15
    }
}
