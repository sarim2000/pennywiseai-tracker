package com.pennywiseai.tracker.notification

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import com.pennywiseai.tracker.R

object AppNotificationChannels {
    const val CHANNEL_TRANSACTIONS = "transaction_notifications"
    const val CHANNEL_BILL_REMINDERS = "bill_reminders"
    const val CHANNEL_DAILY_SUMMARY = "daily_summary"
    const val CHANNEL_BACKUP_ALERTS = "backup_alerts"
    const val CHANNEL_FIN_BRAIN_CRITICAL = "fin_brain_critical"
    const val CHANNEL_FIN_BRAIN_ADVISORY = "fin_brain_advisory"
    const val CHANNEL_BUDGET_ALERTS = "budget_alerts"
    const val CHANNEL_GOAL_PROGRESS = "goal_progress"
    const val CHANNEL_MODEL_DOWNLOAD = "ai_model_download"
    const val CHANNEL_TAGS_REVIEW = "tags_review"
    const val CHANNEL_EMAIL_SYNC = "email_sync"
    const val CHANNEL_EMAIL_CONFLICTS = "email_conflicts"
    const val CHANNEL_SCAN_PROGRESS = "scan_progress"

    /**
     * Initializes all system notification channels on app startup so they are
     * immediately registered with the Android system and visible in
     * Settings > Notifications > Alert types / Notification categories.
     */
    fun init(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        val channels = listOf(
            NotificationChannel(
                CHANNEL_TRANSACTIONS,
                context.getString(R.string.notif_txn_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.getString(R.string.notif_txn_channel_description)
            },
            NotificationChannel(
                CHANNEL_BILL_REMINDERS,
                context.getString(R.string.bill_reminder_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.getString(R.string.bill_reminder_channel_description)
            },
            NotificationChannel(
                CHANNEL_DAILY_SUMMARY,
                context.getString(R.string.notif_daily_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.getString(R.string.notif_daily_channel_description)
            },
            NotificationChannel(
                CHANNEL_BACKUP_ALERTS,
                "Backup Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Alerts when scheduled backups fail"
            },
            NotificationChannel(
                CHANNEL_FIN_BRAIN_CRITICAL,
                context.getString(R.string.fin_brain_channel_critical_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.fin_brain_channel_critical_desc)
            },
            NotificationChannel(
                CHANNEL_FIN_BRAIN_ADVISORY,
                context.getString(R.string.fin_brain_channel_advisory_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.getString(R.string.fin_brain_channel_advisory_desc)
            },
            NotificationChannel(
                CHANNEL_BUDGET_ALERTS,
                context.getString(R.string.notif_budget_channel_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.notif_budget_channel_desc)
            },
            NotificationChannel(
                CHANNEL_GOAL_PROGRESS,
                context.getString(R.string.notif_goal_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.getString(R.string.notif_goal_channel_desc)
            },
            NotificationChannel(
                CHANNEL_MODEL_DOWNLOAD,
                context.getString(R.string.chat_download_notification_title),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.getString(R.string.chat_download_notification_description)
                setShowBadge(false)
            },
            NotificationChannel(
                CHANNEL_TAGS_REVIEW,
                context.getString(R.string.notif_tags_review_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.getString(R.string.notif_tags_review_channel_desc)
            },
            NotificationChannel(
                CHANNEL_EMAIL_SYNC,
                context.getString(R.string.notif_email_sync_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.getString(R.string.notif_email_sync_channel_desc)
                setShowBadge(false)
            },
            NotificationChannel(
                CHANNEL_EMAIL_CONFLICTS,
                context.getString(R.string.notif_email_conflict_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.getString(R.string.notif_email_conflict_channel_desc)
            },
            NotificationChannel(
                CHANNEL_SCAN_PROGRESS,
                context.getString(R.string.notif_scan_progress_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.getString(R.string.notif_scan_progress_channel_desc)
                setShowBadge(false)
            }
        )

        nm.createNotificationChannels(channels)
    }
}
