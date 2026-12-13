package com.pennywiseai.tracker.worker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.pennywiseai.tracker.MainActivity
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.domain.finbrain.FinBrainAlertCandidate
import com.pennywiseai.tracker.domain.finbrain.FinBrainAlertSeverity
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FinancialBrainNotificationDispatcher @Inject constructor(
    @ApplicationContext private val context: Context
) {
    fun canPostNotifications(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        }
        return true
    }

    fun dispatch(alerts: List<FinBrainAlertCandidate>) {
        if (alerts.isEmpty() || !canPostNotifications()) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        ensureChannels(nm)

        for (alert in alerts) {
            val channelId = when (alert.severity) {
                FinBrainAlertSeverity.CRITICAL -> CHANNEL_CRITICAL
                FinBrainAlertSeverity.ADVISORY -> CHANNEL_ADVISORY
            }
            val priority = when (alert.severity) {
                FinBrainAlertSeverity.CRITICAL -> NotificationCompat.PRIORITY_HIGH
                FinBrainAlertSeverity.ADVISORY -> NotificationCompat.PRIORITY_DEFAULT
            }

            val launchIntent = Intent(context, MainActivity::class.java).apply {
                action = ACTION_OPEN_FINANCIAL_BRAIN
                putExtra(EXTRA_OPEN_FINANCIAL_BRAIN, true)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                alert.notificationId,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(context, channelId)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle(alert.title)
                .setContentText(alert.body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(alert.body))
                .setPriority(priority)
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .build()

            try {
                nm.notify(alert.notificationId, notification)
            } catch (_: SecurityException) {
                // Notification permission revoked concurrently; fail silently.
            }
        }
    }

    private fun ensureChannels(nm: NotificationManager) {
        val existingCritical = nm.getNotificationChannel(CHANNEL_CRITICAL)
        if (existingCritical == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_CRITICAL,
                    context.getString(R.string.fin_brain_channel_critical_name),
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = context.getString(R.string.fin_brain_channel_critical_desc)
                }
            )
        }
        val existingAdvisory = nm.getNotificationChannel(CHANNEL_ADVISORY)
        if (existingAdvisory == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ADVISORY,
                    context.getString(R.string.fin_brain_channel_advisory_name),
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = context.getString(R.string.fin_brain_channel_advisory_desc)
                }
            )
        }
    }

    companion object {
        const val CHANNEL_CRITICAL = "fin_brain_critical"
        const val CHANNEL_ADVISORY = "fin_brain_advisory"
        const val ACTION_OPEN_FINANCIAL_BRAIN = "com.pennywiseai.tracker.ACTION_OPEN_FINANCIAL_BRAIN"
        const val EXTRA_OPEN_FINANCIAL_BRAIN = "open_financial_brain"
    }
}
