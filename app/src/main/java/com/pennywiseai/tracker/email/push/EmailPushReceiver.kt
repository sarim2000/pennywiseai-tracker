package com.pennywiseai.tracker.email.push

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.pennywiseai.tracker.email.data.EmailPreferencesStore
import com.pennywiseai.tracker.email.model.EmailSyncStrategy
import com.pennywiseai.tracker.email.sync.EmailSyncScheduler
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Receives real-time wake-up broadcasts from `ntfy` (`io.heckel.ntfy.MESSAGE_RECEIVED`)
 * or UnifiedPush (`org.unifiedpush.android.connector.MESSAGE`) and triggers an expedited
 * [EmailSyncScheduler.enqueueImmediateSync] without running a 24x7 PennyWise service.
 */
class EmailPushReceiver : BroadcastReceiver() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface PushEntryPoint {
        fun emailPreferencesStore(): EmailPreferencesStore
        fun emailSyncScheduler(): EmailSyncScheduler
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in SUPPORTED_ACTIONS) return

        val entryPoint = EntryPointAccessors.fromApplication(
            context.applicationContext,
            PushEntryPoint::class.java
        )
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val store = entryPoint.emailPreferencesStore()
                val shouldSync = store.isEmailTrackingEnabled() && shouldTriggerSync(
                    action = action,
                    incomingTopic = intent.getStringExtra(EXTRA_NTFY_TOPIC),
                    incomingMessage = extractMessageText(intent),
                    strategy = store.getSyncStrategy(),
                    configuredTopic = store.getNtfyConfig().topic,
                    configuredSecret = store.readNtfySecret()
                )
                if (shouldSync) {
                    entryPoint.emailSyncScheduler().enqueueImmediateSync(
                        reason = "ntfy_wakeup",
                        expedited = true
                    )
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun extractMessageText(intent: Intent): String? {
        intent.getStringExtra(EXTRA_NTFY_MESSAGE)?.let { return it }
        intent.getByteArrayExtra(EXTRA_UP_MESSAGE)?.let { bytes ->
            return String(bytes, Charsets.UTF_8)
        }
        return intent.getStringExtra(EXTRA_UP_MESSAGE)
    }

    companion object {
        const val ACTION_NTFY_MESSAGE = "io.heckel.ntfy.MESSAGE_RECEIVED"
        const val ACTION_UNIFIEDPUSH_MESSAGE = "org.unifiedpush.android.connector.MESSAGE"
        const val EXTRA_NTFY_TOPIC = "topic"
        const val EXTRA_NTFY_MESSAGE = "message"
        const val EXTRA_UP_MESSAGE = "message"

        private val SUPPORTED_ACTIONS = setOf(ACTION_NTFY_MESSAGE, ACTION_UNIFIEDPUSH_MESSAGE)

        internal fun shouldTriggerSync(
            action: String,
            incomingTopic: String?,
            incomingMessage: String?,
            strategy: EmailSyncStrategy,
            configuredTopic: String,
            configuredSecret: String?
        ): Boolean {
            if (strategy != EmailSyncStrategy.NTFY_WAKEUP) return false
            if (action !in SUPPORTED_ACTIONS) return false

            if (action == ACTION_NTFY_MESSAGE && configuredTopic.isNotBlank()) {
                if (!incomingTopic.equals(configuredTopic.trim(), ignoreCase = true)) {
                    return false
                }
            }

            if (!configuredSecret.isNullOrBlank()) {
                val msg = incomingMessage.orEmpty()
                if (!msg.contains(configuredSecret)) {
                    return false
                }
            }
            return true
        }
    }
}
