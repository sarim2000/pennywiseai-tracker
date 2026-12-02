package com.pennywiseai.tracker.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.pennywiseai.tracker.MainActivity
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.utils.inAppLanguage

/**
 * The "ask me" prompt: something of mine waits for a Share / Keep mine tap. It
 * never names an amount, a merchant or the partner, so nothing of the purchase
 * shows on the lock screen; the choice itself is made on the Household screen.
 */
object HouseholdAskNotification {
    private const val CHANNEL_ID = "household_ask"
    private const val ID = 0x4855
    private const val TAG = "household_ask"

    /** Posts the prompt for [waiting] entries; without [alert] it only updates one still showing. */
    fun show(context: Context, waiting: Int, alert: Boolean) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (waiting <= 0) {
            manager.cancel(TAG, ID)
            return
        }
        if (!alert && manager.activeNotifications.none { it.tag == TAG && it.id == ID }) return
        val res = context.inAppLanguage()
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, res.getString(R.string.household_ask_channel), NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = res.getString(R.string.household_ask_channel_description) }
        )
        val open = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_OPEN_HOUSEHOLD, true)
        }
        val text = res.resources.getQuantityString(R.plurals.household_ask_text, waiting, waiting)
        manager.notify(
            TAG,
            ID,
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(res.getString(R.string.household_ask_title))
                .setContentText(text)
                .setContentIntent(PendingIntent.getActivity(context, ID, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .build()
        )
    }
}
