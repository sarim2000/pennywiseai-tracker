package com.pennywiseai.tracker.receiver

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.widget.Toast
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.core.TransactionWidgets
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.manager.ConscienceNotifier
import com.pennywiseai.tracker.data.preferences.NotificationPreferences
import com.pennywiseai.tracker.data.repository.TransactionGroupRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.domain.conscience.ConscienceReaction
import com.pennywiseai.tracker.domain.usecase.DeleteTransactionUseCase
import com.pennywiseai.tracker.domain.usecase.LearnCategoryUseCase
import com.pennywiseai.tracker.domain.usecase.TrackRepeatChargeUseCase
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
        fun notificationPreferences(): NotificationPreferences
        fun transactionWidgets(): TransactionWidgets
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
        const val ACTION_ONLY_THIS_ONE = "com.pennywiseai.tracker.ACTION_ONLY_THIS_ONE"
        const val ACTION_EXCLUDE = "com.pennywiseai.tracker.ACTION_EXCLUDE"
        const val ACTION_UNDO_EXCLUDE = "com.pennywiseai.tracker.ACTION_UNDO_EXCLUDE"
        const val ACTION_TRACK_RECURRING = "com.pennywiseai.tracker.ACTION_TRACK_RECURRING"
        const val ACTION_UPDATE_PRICE = "com.pennywiseai.tracker.ACTION_UPDATE_PRICE"
        const val ACTION_ADD_TAUGHT = "com.pennywiseai.tracker.ACTION_ADD_TAUGHT"
        const val ACTION_REMOVE_FROM_TRIP = "com.pennywiseai.tracker.ACTION_REMOVE_FROM_TRIP"
        private const val EXTRA_TRIP_ID = "trip_id"
        private const val EXTRA_UNRECOGNIZED_SMS_ID = "unrecognized_sms_id"
        const val ACTION_CONSCIENCE_RETIRE = "com.pennywiseai.tracker.ACTION_CONSCIENCE_RETIRE"
        const val ACTION_CONSCIENCE_LIKE = "com.pennywiseai.tracker.ACTION_CONSCIENCE_LIKE"
        private const val EXTRA_CONSCIENCE_LINE_KEY = "conscience_line_key"
        private const val EXTRA_CONSCIENCE_REMARK_ID = "conscience_remark_id"
        private const val EXTRA_BILLING_CYCLE = "billing_cycle"
        private const val EXTRA_SUBSCRIPTION_ID = "subscription_id"
        private const val EXTRA_PREVIOUS_CATEGORY = "previous_category"
        private const val EXTRA_MERCHANT = "merchant"
        private const val EXTRA_PREVIOUS_MAPPING = "previous_mapping"
        private const val EXTRA_MOVED_IDS = "moved_ids"
        private const val EXTRA_MAPPED_AT = "mapped_at"

        /** The learned note's Undo: carries everything [LearnCategoryUseCase.undo] needs. */
        fun undoIntent(context: Context, requestCode: Int, notificationId: Int, learned: LearnCategoryUseCase.Learned): PendingIntent =
            learnedIntent(context, requestCode, notificationId, learned, ACTION_UNDO_LEARN)

        /** The learned note's "Only this one": keeps the pick, forgets the lesson ([LearnCategoryUseCase.forget]). */
        fun onlyThisOneIntent(context: Context, requestCode: Int, notificationId: Int, learned: LearnCategoryUseCase.Learned): PendingIntent =
            learnedIntent(context, requestCode, notificationId, learned, ACTION_ONLY_THIS_ONE)

        private fun learnedIntent(
            context: Context,
            requestCode: Int,
            notificationId: Int,
            learned: LearnCategoryUseCase.Learned,
            intentAction: String
        ): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                requestCode,
                Intent(context, NotificationActionReceiver::class.java).apply {
                    action = intentAction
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

        /** The alert's "Update price": [subscriptionId], the bill the alert names, now bills the transaction's amount. */
        fun updatePriceIntent(
            context: Context,
            requestCode: Int,
            transactionId: Long,
            notificationId: Int,
            subscriptionId: Long
        ): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                requestCode,
                Intent(context, NotificationActionReceiver::class.java).apply {
                    action = ACTION_UPDATE_PRICE
                    putExtra(EXTRA_SUBSCRIPTION_ID, subscriptionId)
                    putExtra(EXTRA_TRANSACTION_ID, transactionId)
                    putExtra(EXTRA_NOTIFICATION_ID, notificationId)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        /**
         * "Liked it" ([liked]) or "Not this one" on remark [remarkId]. The remark id is in
         * the data URI too, so a sample and a real remark shown together keep their own
         * extras: same action and request code would otherwise share one PendingIntent.
         */
        fun conscienceReactionIntent(context: Context, remarkId: Long, lineKey: String, liked: Boolean): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                0,
                Intent(context, NotificationActionReceiver::class.java).apply {
                    action = if (liked) ACTION_CONSCIENCE_LIKE else ACTION_CONSCIENCE_RETIRE
                    data = Uri.parse("pennywise://conscience/$remarkId/${if (liked) "like" else "retire"}")
                    putExtra(EXTRA_CONSCIENCE_REMARK_ID, remarkId)
                    putExtra(EXTRA_CONSCIENCE_LINE_KEY, lineKey)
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

        val isConscience = intent.action == ACTION_CONSCIENCE_LIKE || intent.action == ACTION_CONSCIENCE_RETIRE
        if (transactionId == -1L && !isConscience) {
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
                            refreshWidgets(context)
                        }.onFailure { Log.e(TAG, "Error undoing a learned category", it) }
                        SmsBroadcastReceiver.undoLearnedNotification(context, notificationId)
                    }
                    ACTION_ONLY_THIS_ONE -> {
                        // The pick stands as a one-off: the note stays, minus the lesson. Its Undo
                        // now reverts just this row, and a pending bill action carries over. Posted
                        // under the pick lock; on a stale tap a newer note owns the slot, so leave it.
                        runCatching {
                            val learned = intent.toLearned(transactionId) ?: return@runCatching
                            entryPoint.learnCategoryUseCase().forget(learned) {
                                SmsBroadcastReceiver.showLearnedNotification(
                                    context,
                                    notificationId,
                                    learned.copy(merchant = null, previousMapping = null, mappedAt = null, movedIds = emptyList())
                                )
                            }
                            refreshWidgets(context)
                        }.onFailure { Log.e(TAG, "Error forgetting a learned category", it) }
                    }
                    ACTION_TRACK_RECURRING -> {
                        val cycle = intent.getStringExtra(EXTRA_BILLING_CYCLE)
                        val tracked = runCatching {
                            cycle?.let { entryPoint.trackRepeatChargeUseCase().track(transactionId, it) }
                        }.onFailure { Log.e(TAG, "Error tracking a repeat charge", it) }.getOrNull()
                        SmsBroadcastReceiver.showTrackingNotification(context, notificationId, transactionId, tracked)
                    }
                    ACTION_UPDATE_PRICE -> {
                        // An alert from before it carried its bill changes nothing: the bill's menu still offers the price.
                        val subscriptionId = intent.getLongExtra(EXTRA_SUBSCRIPTION_ID, -1L)
                        val updated = runCatching {
                            entryPoint.trackRepeatChargeUseCase().applyPriceChangeTo(subscriptionId, transactionId)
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
                            // Checked and unlinked in one DAO transaction: a stale tap after a move does nothing.
                            if (txn != null && trip != null && groups.removeTransactionFromGroupIfIn(transactionId, trip.id)) {
                                SmsBroadcastReceiver.showRemovedFromTripNotification(context, notificationId, txn, trip.name)
                            } else {
                                dismissNotification(context, notificationId)
                            }
                        }.onFailure { Log.e(TAG, "Error removing a transaction from its trip", it) }
                    }
                    ACTION_CONSCIENCE_LIKE, ACTION_CONSCIENCE_RETIRE -> {
                        runCatching { reactToConscience(context, entryPoint.notificationPreferences(), intent) }
                            .onFailure { Log.e(TAG, "Error applying a conscience reaction", it) }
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

    private suspend fun reactToConscience(context: Context, preferences: NotificationPreferences, intent: Intent) {
        // A remark posted before reactions had ids carries only its line key.
        val remarkId = intent.getLongExtra(EXTRA_CONSCIENCE_REMARK_ID, ConscienceNotifier.NO_REMARK_ID)
        val lineKey = intent.getStringExtra(EXTRA_CONSCIENCE_LINE_KEY).orEmpty()
        val liked = intent.action == ACTION_CONSCIENCE_LIKE
        val message = when {
            remarkId == ConscienceNotifier.SAMPLE_REMARK_ID -> R.string.conscience_confirm_sample
            // Nothing changed (already rated, or the line already stands that way): the remark just goes away.
            !preferences.reactToConscience(
                remarkId,
                lineKey,
                if (liked) ConscienceReaction.LIKED else ConscienceReaction.RETIRED
            ) -> null
            liked -> R.string.conscience_confirm_like
            else -> R.string.conscience_confirm_dislike
        }
        ConscienceNotifier.showConfirmation(context, remarkId, message)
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
                refreshWidgets(context)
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
            refreshWidgets(context)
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
            refreshWidgets(context)
        } catch (e: Exception) {
            Log.e(TAG, "Error changing category", e)
        }
    }

    private fun refreshWidgets(context: Context) = EntryPointAccessors.fromApplication(
        context.applicationContext,
        NotificationActionReceiverEntryPoint::class.java
    ).transactionWidgets().refresh()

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
                    // The message is still in Unrecognized SMS, so keep the alert pointing there.
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context.applicationContext, R.string.teach_booking_failed, Toast.LENGTH_LONG).show()
                    }
                } else {
                    SmsBroadcastReceiver.cancelSuggestion(context, smsId)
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
