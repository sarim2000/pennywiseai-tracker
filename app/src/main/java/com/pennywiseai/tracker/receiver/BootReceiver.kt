package com.pennywiseai.tracker.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.pennywiseai.tracker.backup.folder.ScheduledFolderBackupScheduler
import com.pennywiseai.tracker.backup.repository.BackupProfileRepository
import com.pennywiseai.tracker.backup.scheduler.BackupScheduleManager
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.webhook.WebhookSyncScheduler
import com.pennywiseai.tracker.email.data.EmailPreferencesStore
import com.pennywiseai.tracker.email.idle.ImapIdleService
import com.pennywiseai.tracker.email.model.ConnectionMode
import com.pennywiseai.tracker.email.model.EmailSyncStrategy
import com.pennywiseai.tracker.email.sync.EmailSyncScheduler
import com.pennywiseai.tracker.widget.BudgetWidgetUpdateWorker
import com.pennywiseai.tracker.widget.CategoryPieWidgetUpdateWorker
import com.pennywiseai.tracker.widget.GoalWidgetUpdateWorker
import com.pennywiseai.tracker.widget.RecentTransactionsWidgetUpdateWorker
import com.pennywiseai.tracker.worker.BillReminderWorker
import com.pennywiseai.tracker.worker.DailySummaryWorker
import com.pennywiseai.tracker.worker.FinancialBrainAdvisoryWorker
import com.pennywiseai.tracker.worker.MonthlyGoalProgressWorker
import com.pennywiseai.tracker.worker.RecurringTransactionWorker
import com.pennywiseai.tracker.worker.TagsReviewWorker
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Re-arms scheduled workers, reminders, backups, email sync, and widget updates
 * after a device reboot or app package update so background features stay active
 * even before the user opens the app.
 */
class BootReceiver : BroadcastReceiver() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface BootEntryPoint {
        fun userPreferencesRepository(): UserPreferencesRepository
        fun scheduledFolderBackupScheduler(): ScheduledFolderBackupScheduler
        fun backupProfileRepository(): BackupProfileRepository
        fun backupScheduleManager(): BackupScheduleManager
        fun webhookSyncScheduler(): WebhookSyncScheduler
        fun emailSyncScheduler(): EmailSyncScheduler
        fun emailPreferencesStore(): EmailPreferencesStore
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action !in SUPPORTED_ACTIONS) return

        val appContext = context.applicationContext
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                withTimeoutOrNull(8_500L) {
                    val entryPoint = EntryPointAccessors.fromApplication(appContext, BootEntryPoint::class.java)
                    val prefs = entryPoint.userPreferencesRepository()

                    runCatching {
                        if (prefs.isScheduledFolderBackupEnabled()) {
                            entryPoint.scheduledFolderBackupScheduler().schedule()
                        }
                    }

                    runCatching {
                        entryPoint.backupProfileRepository().getAllProfiles().forEach { profile ->
                            if (profile.isEnabled) {
                                entryPoint.backupScheduleManager().scheduleProfile(profile)
                            }
                        }
                    }

                    runCatching {
                        RecurringTransactionWorker.enqueuePeriodic(appContext)
                        RecurringTransactionWorker.enqueueOneShotCatchUp(appContext)
                    }

                    runCatching {
                        BillReminderWorker.enqueuePeriodic(appContext)
                    }

                    runCatching {
                        DailySummaryWorker.sync(appContext, prefs.dailySummaryEnabled.first())
                    }

                    runCatching {
                        val finBrainProfile = prefs.finBrainProfile.first()
                        FinancialBrainAdvisoryWorker.sync(
                            appContext,
                            finBrainProfile.enabled && finBrainProfile.isProfileComplete
                        )
                    }

                    runCatching {
                        MonthlyGoalProgressWorker.sync(
                            appContext,
                            prefs.goalProgressNotificationEnabled.first()
                        )
                    }

                    runCatching {
                        TagsReviewWorker.sync(
                            appContext,
                            prefs.tagsReviewEnabled.first(),
                            prefs.tagsReviewPeriod.first()
                        )
                    }

                    runCatching { entryPoint.webhookSyncScheduler().syncScheduleOnce() }

                    runCatching {
                        val emailPrefs = entryPoint.emailPreferencesStore()
                        entryPoint.emailSyncScheduler().syncScheduleOnce()
                        val trackingEnabled = emailPrefs.emailTrackingEnabledFlow.first()
                        val imapConfig = emailPrefs.getImapConfig()
                        val strategy = emailPrefs.syncStrategyFlow.first()
                        if (trackingEnabled &&
                            imapConfig.hasPassword &&
                            imapConfig.email.isNotBlank() &&
                            strategy == EmailSyncStrategy.IMAP_IDLE
                        ) {
                            val started = runCatching { ImapIdleService.start(appContext) }.isSuccess
                            if (!started) {
                                // Android 14+ restricts starting dataSync FGS directly from BOOT_COMPLETED;
                                // enqueue a WorkManager catch-up pull so no transactions are missed.
                                entryPoint.emailSyncScheduler().enqueueImmediateSync("boot_idle_fallback")
                            }
                        }
                    }

                    runCatching {
                        BudgetWidgetUpdateWorker.enqueuePeriodicUpdate(appContext)
                        CategoryPieWidgetUpdateWorker.enqueuePeriodicUpdate(appContext)
                        RecentTransactionsWidgetUpdateWorker.enqueuePeriodicUpdate(appContext)
                        GoalWidgetUpdateWorker.enqueueOneShot(appContext)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to re-arm schedules on $action", e)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "BootReceiver"
        private val SUPPORTED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON"
        )
    }
}
