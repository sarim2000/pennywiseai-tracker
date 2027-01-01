package com.pennywiseai.tracker.receiver

import android.content.Context
import com.pennywiseai.tracker.data.email.EmailSuggestions
import com.pennywiseai.tracker.data.manager.TaughtMessageBooker
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** [EmailSuggestions] through the same suggestion path tracked apps' notifications take. */
class ReceiverEmailSuggestions @Inject constructor(
    @ApplicationContext private val context: Context,
    private val booker: TaughtMessageBooker,
) : EmailSuggestions {

    override suspend fun offer(sender: String, body: String, timestamp: Long, verified: Boolean) {
        val parsed = booker.read(sender, body, timestamp)
        if (parsed != null && booker.isBooked(parsed)) return // the bank's SMS got there first
        SmsBroadcastReceiver.suggestFromLearnedSender(
            context, sender, body, timestamp,
            fromTrackedApp = true, // a sender the user reads mail from: whatever reads as money is listed
            mayAutoAdd = verified,
            // The first check can find months of payments: they are listed, without an alert for each.
            mayAlert = System.currentTimeMillis() - timestamp < ALERT_WITHIN_MS
        )
    }

    private companion object {
        const val ALERT_WITHIN_MS = 24 * 60 * 60 * 1000L
    }
}
