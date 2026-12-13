package com.pennywiseai.tracker.worker

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import com.pennywiseai.tracker.MainActivity
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.notification.AppNotificationChannels
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Builds persistent foreground [ForegroundInfo] notifications for SMS and Email background scans,
 * showing live count, progress bar, estimated time remaining, and a WorkManager Cancel action.
 */
object ScanNotificationHelper {

    const val SMS_NOTIFICATION_ID = 4301
    const val EMAIL_NOTIFICATION_ID = 4302

    fun createForegroundInfo(
        context: Context,
        workId: UUID,
        notificationId: Int,
        title: String,
        processed: Int,
        total: Int,
        estimatedRemainingMs: Long
    ): ForegroundInfo {
        AppNotificationChannels.init(context)

        val openAppIntent = PendingIntent.getActivity(
            context,
            notificationId,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val cancelPendingIntent = WorkManager.getInstance(context).createCancelPendingIntent(workId)

        val contentText = buildString {
            if (total > 0) {
                append("$processed of $total processed")
                if (estimatedRemainingMs > 0L && processed < total) {
                    append(" • ~")
                    append(formatRemainingTime(estimatedRemainingMs))
                    append(" left")
                }
            } else {
                append(context.getString(R.string.scan_notification_starting))
            }
        }

        val notification = NotificationCompat.Builder(context, AppNotificationChannels.CHANNEL_SCAN_PROGRESS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setTicker(title)
            .setContentText(contentText)
            .setProgress(total.coerceAtLeast(0), processed.coerceIn(0, total.coerceAtLeast(0)), total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(openAppIntent)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                context.getString(R.string.sms_scan_cancel),
                cancelPendingIntent
            )
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notificationId, notification)
        }
    }

    internal fun formatRemainingTime(remainingMs: Long): String {
        val totalSeconds = TimeUnit.MILLISECONDS.toSeconds(remainingMs).coerceAtLeast(1L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return when {
            hours > 0L -> "${hours}h ${minutes}m"
            minutes > 0L -> "${minutes}m ${seconds}s"
            else -> "${seconds}s"
        }
    }
}
