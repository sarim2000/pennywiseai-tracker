package com.pennywiseai.tracker.receiver

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.pennywiseai.parser.core.bank.BankParserFactory
import com.pennywiseai.tracker.data.manager.ConscienceManager
import com.pennywiseai.tracker.data.manager.SmsTransactionProcessor
import com.pennywiseai.tracker.data.manager.TransactionDeduplication
import com.pennywiseai.tracker.data.mapper.toEntity
import com.pennywiseai.tracker.data.notification.BankNotificationConfig
import com.pennywiseai.tracker.data.preferences.TrackedNotificationAppsStore
import com.pennywiseai.tracker.data.repository.BankNotificationRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.worker.BankNotificationRetryWorker
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Notification listener that ingests bank app notifications and routes them
 * through the existing parser pipeline.
 */
class BankNotificationListenerService : NotificationListenerService() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface NotificationListenerEntryPoint {
        fun smsTransactionProcessor(): SmsTransactionProcessor
        fun bankNotificationRepository(): BankNotificationRepository
        fun transactionRepository(): TransactionRepository
        fun trackedNotificationAppsStore(): TrackedNotificationAppsStore
        fun conscienceManager(): ConscienceManager
    }

    companion object {
        private const val TAG = "BankNotificationListener"
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val packageName = sbn.packageName ?: return
        // Our own alerts ("Spent … at …?") must never feed back in.
        if (packageName == this.packageName) return

        val entryPoint = EntryPointAccessors.fromApplication(
            applicationContext,
            NotificationListenerEntryPoint::class.java
        )
        val allowed = BankNotificationConfig.isAllowed(packageName)
        if (!allowed && !entryPoint.trackedNotificationAppsStore().isTracked(packageName)) {
            return
        }

        if (BankNotificationConfig.skipsPost(sbn.notification.flags, trackedApp = !allowed)) return

        val body = BankNotificationConfig.extractMessage(sbn.notification)
        if (body.isBlank()) {
            return
        }

        // #994 step 4: an app the user picked, with no parser of its own. Offer what
        // the generic extractor reads as a suggestion; never book it directly.
        if (!allowed) {
            serviceScope.launch {
                try {
                    // The package is the sender: it keeps two apps with one name apart.
                    SmsBroadcastReceiver.suggestFromLearnedSender(
                        applicationContext, packageName, body, sbn.postTime, fromTrackedApp = true
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to suggest from tracked app notification", e)
                }
            }
            return
        }
        val processor = entryPoint.smsTransactionProcessor()
        val notificationRepository = entryPoint.bankNotificationRepository()
        val transactionRepository = entryPoint.transactionRepository()
        val senderAlias = BankNotificationConfig.senderAlias(packageName)
        val timestamp = sbn.postTime

        serviceScope.launch {
            var notificationId: Long? = null
            try {
                notificationId = notificationRepository.logNotification(
                    packageName = packageName,
                    senderAlias = senderAlias,
                    messageBody = body,
                    postedAtMillis = timestamp
                ).takeIf { it > 0 }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to store bank notification", e)
            }

            try {
                // Two-layer cross-channel dedup. Layer 1: exact transaction
                // hash (the same value the SMS path stores) — identical bodies
                // dedup here. Layer 2: same bank + merchant + amount within a
                // ±2-minute window — catches the same charge whose sender code
                // or body text differs between the SMS and the notification. The account
                // compared is the saved row's as parsed, not where a rule moved it.
                val parsed = BankParserFactory.getParsers(senderAlias)
                    .firstNotNullOfOrNull { it.parse(body, senderAlias, timestamp) }
                if (parsed != null) {
                    val incoming = parsed.toEntity()
                    val hashMatch = incoming.transactionHash
                        ?.let { transactionRepository.getTransactionByHash(it) } != null
                    val eventTime = LocalDateTime.ofInstant(
                        Instant.ofEpochMilli(timestamp), ZoneId.systemDefault()
                    )
                    val nearby = transactionRepository.getTransactionByAmountAndDate(
                        parsed.amount,
                        eventTime.minusMinutes(2),
                        eventTime.plusMinutes(2)
                    )
                    if (hashMatch || nearby.any { TransactionDeduplication.isSameSourceCharge(it, incoming) }) {
                        Log.d(TAG, "Notification matches existing transaction (dedup)")
                        notificationId?.let { notificationRepository.markProcessed(it, null) }
                        return@launch
                    }
                }

                val result = processor.processAndSaveTransaction(
                    sender = senderAlias,
                    body = body,
                    timestamp = timestamp
                )
                if (result.success || result.intentionallySkipped) {
                    // An ignored account is settled, not failed — leaving it
                    // unprocessed would have it re-parsed by every retry run
                    // and never cleared (#826).
                    notificationId?.let {
                        notificationRepository.markProcessed(it, result.transactionId)
                    }
                }
                if (!result.success) {
                    Log.d(TAG, "Notification skipped: ${result.reason}")
                } else if (result.transactionId != null) {
                    entryPoint.conscienceManager().onLiveTransaction(result.transactionId, timestamp)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to process bank notification", e)
                BankNotificationRetryWorker.enqueue(applicationContext)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }
}
