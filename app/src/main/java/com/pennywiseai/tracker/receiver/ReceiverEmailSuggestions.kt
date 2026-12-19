package com.pennywiseai.tracker.receiver

import android.content.Context
import com.pennywiseai.tracker.data.email.EmailSuggestions
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** [EmailSuggestions] through the same suggestion path tracked apps' notifications take. */
class ReceiverEmailSuggestions @Inject constructor(
    @ApplicationContext private val context: Context
) : EmailSuggestions {

    override suspend fun offer(sender: String, body: String, timestamp: Long, tracked: Boolean) =
        SmsBroadcastReceiver.suggestFromLearnedSender(context, sender, body, timestamp, fromTrackedApp = tracked)
}
