package com.pennywiseai.tracker.receiver

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.Toast
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.repository.TransactionGroupRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.domain.usecase.DeleteTransactionUseCase
import com.pennywiseai.tracker.domain.usecase.LearnCategoryUseCase
import com.pennywiseai.tracker.domain.usecase.TrackRepeatChargeUseCase
import com.pennywiseai.tracker.widget.WidgetRefresher
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime

/**
 * BroadcastReceiver that handles actions from transaction notifications.
 * Supports updating category, excluding from totals, confirming, and deleting transactions.
 */
class NotificationActionReceiver : BroadcastReceiver() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface NotificationActionReceiverEntryPoint {
        fun learnCategoryUseCase(): LearnCategoryUseCase
        fun deleteTransactionUseCase(): DeleteTransactionUseCase
        fun transactionRepository(): TransactionRepository
        fun trackRepeatChargeUseCase(): TrackRepeatChargeUseCase
        fun taughtMessageBooker(): com.pennywiseai.tracker.data.manager.TaughtMessageBooker
        fun transactionGroupRepository(): TransactionGroupRepository
    }

    companion object {
        private const val TAG = "NotificationActionReceiver"

        const val ACTION_DELETE_TRANSACTION = "com.pennywiseai.tracker.ACTION_DELETE_TRANSACTION"
        const val ACTION_CONFIRM_TRANSACTION = "com.pennywiseai.tracker.ACTION_CONFIRM_TRANSACTION"
        const val ACTION_CHANGE_CATEGORY = "com.pennywiseai.tracker.ACTION_CHANGE_CATEGORY"
        const val EXTRA_TRANSACTION_ID = "transaction_id"
        const val EXTRA_NOTIFICATION_ID = "notification_id"
        const val EXTRA_NEW_CATEGORY = "new_category"
        const val ACTION_UNDO_LEARN = "com.pennywiseai.tracker.ACTION_UNDO_LEARN"
        const val ACTION_EXCLUDE = "com.pennywiseai.tracker.ACTION_EXCLUDE"
        const val ACTION_UNDO_EXCLUDE = "com.pennywiseai.tracker.ACTION_UNDO_EXCLUDE"
        const val ACTION_TRACK_RECURRING = "com.pennywiseai.tracker.ACTION_TRACK_RECURRING"
        const val ACTION_UPDATE_PRICE = "com.pennywiseai.tracker.ACTION_UPDATE_PRICE"
        const val ACTION_ADD_TAUGHT = "com.pennywiseai.tracker.ACTION_ADD_TAUGHT"
        const val ACTION_REMOVE_FROM_TRIP = "com.pennywiseai.tracker.ACTION_REMOVE_FROM_TRIP"
        private const val EXTRA_TRIP_ID = "trip_id"
        private const val EXTRA_UNRECOGNIZED_SMS_ID = "unrecognized_sms_id"
        private const val EXTRA_BILLING_CYCLE = "billing_cycle"
        private const val EXTRA_PREVIOUS_CATEGORY = "previous_category"
        private const val EXTRA_MERCHANT = "merchant"
        private const val EXTRA_PREVIOUS_MAPPING = "previous_mapping"
        private const val EXTRA_MOVED_IDS = "moved_ids"
        private const val EXTRA_MAPPED_AT = "mapped_at"

        /** The learned note's Undo: carries everything [LearnCategoryUseCase.undo] needs. */
        fun undoIntent(context: Context, requestCode: Int, notificationId: Int, learned: LearnCategoryUseCase.Learned): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                requestCode,
                Intent(context, NotificationActionReceiver::class.java).apply {
                    action = ACTION_UNDO_LEARN
                    putExtra(EXTRA_TRANSACTION_ID, learned.transactionId)
                    putExtra(EXTRA_NOTIFICATION_ID, notificationId)
                    putExtra(EXTRA_NEW_CATEGORY, learned.category)
                    putExtra(EXTRA_PREVIOUS_CATEGORY, learned.previousCategory)
                    putExtra(EXTRA_MERCHANT, learned.merchant)
                    putExtra(EXTRA_PREVIOUS_MAPPING, learned.previousMapping)
                    putExtra(EXTRA_MOVED_IDS, learned.movedIds.toLongArray())
                    putExtra(EXTRA_MAPPED_AT, learned.mappedAt?.toString())
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        /** The alert's "Remove from trip": takes the transaction out of trip [tripId] through the same path as the screens. */
        fun removeFromTripIntent(context: Context, requestCode: Int, transactionId: Long, notificationId: Int, tripId: Long): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                requestCode,
                Intent(context, NotificationActionReceiver::class.java).apply {
                    action = ACTION_REMOVE_FROM_TRIP
                    putExtra(EXTRA_TRANSACTION_ID, transactionId)
                    putExtra(EXTRA_NOTIFICATION_ID, notificationId)
                    putExtra(EXTRA_TRIP_ID, tripId)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        /** "Add" on a message the user taught PennyWise to read: their one-tap confirmation (#279). */
        fun addTaughtIntent(context: Context, requestCode: Int, unrecognizedSmsId: Long): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                requestCode,
                Intent(context, NotificationActionReceiver::class.java).apply {
                    action = ACTION_ADD_TAUGHT
                    putExtra(EXTRA_UNRECOGNIZED_SMS_ID, unrecognizedSmsId)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        /** "Not an expense"/"Not income" ([undo] false) and its Undo ([undo] true). */
        fun excludeIntent(context: Context, requestCode: Int, transactionId: Long, notificationId: Int, undo: Boolean): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                requestCode,
                Intent(context, NotificationActionReceiver::class.java).apply {
                    action = if (undo) ACTION_UNDO_EXCLUDE else ACTION_EXCLUDE
                    putExtra(EXTRA_TRANSACTION_ID, transactionId)
                    putExtra(EXTRA_NOTIFICATION_ID, notificationId)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        /** The alert's "Track as … bill": tracks the transaction's merchant as a [billingCycle] bill. */
        fun trackIntent(context: Context, requestCode: Int, transactionId: Long, notificationId: Int, billingCycle: String): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                requestCode,
                Intent(context, NotificationActionReceiver::class.java).apply {
                    action = ACTION_TRACK_RECURRING
                    putExtra(EXTRA_TRANSACTION_ID, transactionId)
                    putExtra(EXTRA_NOTIFICATION_ID, notificationId)
                    putExtra(EXTRA_BILLING_CYCLE, billingCycle)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        /** The alert's "Update price": the transaction's subscription now bills its amount. */
        fun updatePriceIntent(context: Context, requestCode: Int, transactionId: Long, notificationId: Int): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                requestCode,
                Intent(context, NotificationActionReceiver::class.java).apply {
                    action = ACTION_UPDATE_PRICE
                    putExtra(EXTRA_TRANSACTION_ID, transactionId)
                    putExtra(EXTRA_NOTIFICATION_ID, notificationId)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        private fun Intent.toLearned(transactionId: Long): LearnCategoryUseCase.Learned? {
            val category = getStringExtra(EXTRA_NEW_CATEGORY) ?: return null
            val previous = getStringExtra(EXTRA_PREVIOUS_CATEGORY) ?: return null
            return LearnCategoryUseCase.Learned(
                transactionId = transactionId,
                category = category,
                previousCategory = previous,
                merchant = getStringExtra(EXTRA_MERCHANT),
                previousMapping = getStringExtra(EXTRA_PREVIOUS_MAPPING),
                mappedAt = getStringExtra(EXTRA_MAPPED_AT)?.let { runCatching { java.time.LocalDateTime.parse(it) }.getOrNull() },
                movedIds = getLongArrayExtra(EXTRA_MOVED_IDS)?.toList().orEmpty()
            )
        }
    }

    private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_ADD_TAUGHT) {
            addTaught(context, intent.getLongExtra(EXTRA_UNRECOGNIZED_SMS_ID, -1))
            return
        }
        val transactionId = intent.getLongExtra(EXTRA_TRANSACTION_ID, -1)
        val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1)

        if (transactionId == -1L) {
            Log.e(TAG, "No transaction ID provided")
            return
        }

        val entryPoint = EntryPointAccessors.fromApplication(
            context.applicationContext,
            NotificationActionReceiverEntryPoint::class.java
        )
        val deleteTransactionUseCase = entryPoint.deleteTransactionUseCase()

        val pendingResult = goAsync()
        receiverScope.launch {
            try {
                when (intent.action) {
                    ACTION_DELETE_TRANSACTION -> {
                        deleteTransaction(context, deleteTransactionUseCase, transactionId, notificationId)
                    }
                    ACTION_CONFIRM_TRANSACTION -> {
                        confirmTransaction(context, notificationId)
                    }
                    ACTION_CHANGE_CATEGORY -> {
                        val newCategory = intent.getStringExtra(EXTRA_NEW_CATEGORY)
                        if (newCategory != null) {
                            changeCategory(context, entryPoint.learnCategoryUseCase(), transactionId, newCategory, notificationId)
                        } else {
                            Log.e(TAG, "No category provided")
                        }
                    }
                    ACTION_UNDO_LEARN -> {
                        runCatching {
                            intent.toLearned(transactionId)?.let { entryPoint.learnCategoryUseCase().undo(it) }
                            WidgetRefresher.refreshTransactionWidgets(context)
                        }.onFailure { Log.e(TAG, "Error undoing a learned category", it) }
                        SmsBroadcastReceiver.undoLearnedNotification(context, notificationId)
                    }
                    ACTION_TRACK_RECURRING -> {
                        val cycle = intent.getStringExtra(EXTRA_BILLING_CYCLE)
                        val tracked = runCatching {
                            cycle?.let { entryPoint.trackRepeatChargeUseCase().track(transactionId, it) }
                        }.onFailure { Log.e(TAG, "Error tracking a repeat charge", it) }.getOrNull()
                        SmsBroadcastReceiver.showTrackingNotification(context, notificationId, transactionId, tracked)
                    }
                    ACTION_UPDATE_PRICE -> {
                        val updated = runCatching {
                            entryPoint.trackRepeatChargeUseCase().applyPriceChange(transactionId)
                        }.onFailure { Log.e(TAG, "Error updating a subscription price", it) }.getOrNull()
                        SmsBroadcastReceiver.showTrackingNotification(context, notificationId, transactionId, updated, priceUpdated = true)
                    }
                    ACTION_EXCLUDE, ACTION_UNDO_EXCLUDE -> {
                        val exclude = intent.action == ACTION_EXCLUDE
                        runCatching {
                            val txn = setExcluded(context, entryPoint.transactionRepository(), transactionId, exclude)
                            if (exclude && txn != null) SmsBroadcastReceiver.showExcludedNotification(context, notificationId, txn)
                            else dismissNotification(context, notificationId)
                        }.onFailure { Log.e(TAG, "Error setting excluded=$exclude", it) }
                    }
                    ACTION_REMOVE_FROM_TRIP -> {
                        runCatching {
                            val groups = entryPoint.transactionGroupRepository()
                            val txn = entryPoint.transactionRepository().getTransactionById(transactionId)
                            val trip = groups.getGroupById(intent.getLongExtra(EXTRA_TRIP_ID, -1L))
                            if (txn != null && trip != null && groups.removeTransactionFromGroupIfIn(transactionId, trip.id)) {
                                SmsBroadcastReceiver.showRemovedFromTripNotification(context, notificationId, txn, trip.name)
                            } else {
                                dismissNotification(context, notificationId)
                            }
                        }.onFailure { Log.e(TAG, "Error removing a transaction from its trip", it) }
                    }
                    else -> {
                        Log.w(TAG, "Unknown action: ${intent.action}")
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private suspend fun deleteTransaction(
        context: Context,
        deleteTransactionUseCase: DeleteTransactionUseCase,
        transactionId: Long,
        notificationId: Int
    ) {
        try {
            val deleted = deleteTransactionUseCase(transactionId)
            if (deleted) {
                WidgetRefresher.refreshTransactionWidgets(context)
                Log.d(TAG, "Deleted transaction and shifted balance: $transactionId")
            } else {
                Log.w(TAG, "Transaction not found for deletion: $transactionId")
            }

            // Dismiss the notification
            dismissNotification(context, notificationId)
        } catch (e: Exception) {
            Log.e(TAG, "Error deleting transaction", e)
        }
    }

    /**
     * Counts the transaction out of (or back into) spending/income totals; it
     * stays in history and the balance. A repeat tap writes nothing. Null when
     * the transaction is gone.
     */
    private suspend fun setExcluded(
        context: Context,
        repository: TransactionRepository,
        transactionId: Long,
        excluded: Boolean
    ): TransactionEntity? {
        if (repository.setExcludedFromAnalytics(transactionId, excluded) > 0) {
            WidgetRefresher.refreshTransactionWidgets(context)
        }
        return repository.getTransactionById(transactionId)
    }

    private fun confirmTransaction(context: Context, notificationId: Int) {
        // Simply dismiss the notification - transaction is already saved
        dismissNotification(context, notificationId)
        Log.d(TAG, "Transaction confirmed, notification dismissed")
    }

    private suspend fun changeCategory(
        context: Context,
        learnCategory: LearnCategoryUseCase,
        transactionId: Long,
        newCategory: String,
        notificationId: Int
    ) {
        try {
            learnCategory(transactionId, newCategory) { learned ->
                SmsBroadcastReceiver.showLearnedNotification(context, notificationId, learned)
            }
            WidgetRefresher.refreshTransactionWidgets(context)
        } catch (e: Exception) {
            Log.e(TAG, "Error changing category", e)
        }
    }

    private fun addTaught(context: Context, smsId: Long) {
        if (smsId <= 0) return
        val booker = EntryPointAccessors.fromApplication(
            context.applicationContext,
            NotificationActionReceiverEntryPoint::class.java
        ).taughtMessageBooker()
        val pendingResult = goAsync()
        receiverScope.launch {
            try {
                val outcome = runCatching { booker.bookWaiting(smsId) }
                    .onFailure { Log.e(TAG, "Error adding a taught message", it) }
                    .getOrDefault(com.pennywiseai.tracker.data.manager.TaughtMessageBooker.Outcome.FAILED)
                if (outcome == com.pennywiseai.tracker.data.manager.TaughtMessageBooker.Outcome.FAILED) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, R.string.teach_booking_failed, Toast.LENGTH_SHORT).show()
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun dismissNotification(context: Context, notificationId: Int) {
        if (notificationId != -1) {
            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.cancel(notificationId)
            SmsBroadcastReceiver.updateAlertGroup(context, removedId = notificationId)
        }
    }
}
