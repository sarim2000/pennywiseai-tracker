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
 * The shared-bill reminder, on the assignee's phone only. Unlike the personal bill
 * reminder it never names the bill, an amount or a merchant, so nothing of the
 * household shows on the lock screen; the bill itself is on the Household screen.
 */
object HouseholdBillNotification {
    private const val CHANNEL_ID = "household_bills"
    private const val ID = 0x4842

    /** Transaction alerts use their row id as the notification id: the tag keeps this one apart. */
    private const val TAG = "household_bill"

    /** Posts the reminder for [due] bills; without [alert] it only updates or removes one still showing. */
    fun show(context: Context, due: Int, alert: Boolean) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (due <= 0) {
            manager.cancel(TAG, ID)
            return
        }
        if (!alert && manager.activeNotifications.none { it.tag == TAG && it.id == ID }) return
        val res = context.inAppLanguage()
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, res.getString(R.string.household_bill_channel), NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = res.getString(R.string.household_bill_channel_description) }
        )
        val open = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_OPEN_HOUSEHOLD, true)
        }
        manager.notify(
            TAG,
            ID,
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(res.getString(R.string.household_bill_reminder_title))
                .setContentText(res.resources.getQuantityString(R.plurals.household_bill_reminder_text, due, due))
                .setContentIntent(PendingIntent.getActivity(context, ID, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true)
                // A bill newly handed over alerts even with one showing; a count update doesn't.
                .setOnlyAlertOnce(!alert)
                .build()
        )
    }
}
