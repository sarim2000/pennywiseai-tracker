package com.pennywiseai.tracker.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pennywiseai.tracker.MainActivity
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.dao.TransactionLinkDao
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.receiver.SmsBroadcastReceiver
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.bidiIsolate
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.math.BigDecimal
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Per-transaction daily reminder worker for expected reimbursements.
 *
 * Unlike [BillReminderWorker] (fixed 9 AM), each reimbursable transaction fires at
 * the exact time of day configured on [TransactionEntity.reimbursableDueAt] — starting
 * 3 days before the expected date, continuing daily while overdue, and stopping
 * automatically when linked reimbursements settle it, reminders are turned off, or
 * the transaction is removed/deleted.
 */
@HiltWorker
class ReimbursableReminderWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val transactionDao: TransactionDao,
    private val transactionLinkDao: TransactionLinkDao
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val txId = inputData.getLong(KEY_TRANSACTION_ID, -1L)
        if (txId <= 0L) return Result.success()

        val tx = runCatching { transactionDao.getTransactionById(txId) }
            .onFailure { Log.e(TAG, "Failed to read transaction $txId", it) }
            .getOrNull() ?: return Result.success()

        if (tx.isDeleted || tx.duplicateOfId != null || !tx.reimbursableRemind) {
            return Result.success()
        }
        if (tx.transactionType != TransactionType.EXPENSE && tx.transactionType != TransactionType.CREDIT) {
            return Result.success()
        }
        val expected = tx.reimbursableAmount ?: return Result.success()
        val dueAt = tx.reimbursableDueAt ?: return Result.success()

        val linkedOffset = runCatching {
            transactionLinkDao.getLinksForExpenseSync(txId)
                .fold(BigDecimal.ZERO) { acc, link -> acc + link.expenseAmount }
        }
            .onFailure { Log.e(TAG, "Failed to read links for transaction $txId", it) }
            .getOrDefault(BigDecimal.ZERO)

        val remaining = (expected - linkedOffset).coerceAtLeast(BigDecimal.ZERO)
        if (remaining.signum() <= 0) {
            return Result.success()
        }

        val today = LocalDate.now()
        val daysUntil = ChronoUnit.DAYS.between(today, dueAt.toLocalDate())
        if (daysUntil <= REIMBURSABLE_LEAD_DAYS) {
            postNotification(applicationContext, tx, remaining, daysUntil)
        }

        // Reschedule for the next occurrence at the exact same time of day.
        schedule(applicationContext, txId, dueAt, remind = true)
        return Result.success()
    }

    private fun postNotification(
        context: Context,
        tx: TransactionEntity,
        remaining: BigDecimal,
        daysUntil: Long
    ) {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.reimbursable_reminder_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.getString(R.string.reimbursable_reminder_channel_description)
            }
        )

        val label = context.bidiIsolate(tx.merchantName)
        val title = when {
            daysUntil > 1L -> context.getString(
                R.string.reimbursable_reminder_title_days,
                label,
                daysUntil.toInt()
            )
            daysUntil == 1L -> context.getString(
                R.string.reimbursable_reminder_title_tomorrow,
                label
            )
            daysUntil == 0L -> context.getString(
                R.string.reimbursable_reminder_title_today,
                label
            )
            daysUntil == -1L -> context.getString(
                R.string.reimbursable_reminder_title_overdue_one,
                label
            )
            else -> context.getString(
                R.string.reimbursable_reminder_title_overdue,
                label,
                abs(daysUntil).toInt()
            )
        }

        val openIntent = Intent(context, MainActivity::class.java).apply {
            action = MainActivity.ACTION_OPEN_REIMBURSABLE
            putExtra(SmsBroadcastReceiver.EXTRA_TRANSACTION_ID, tx.id)
            putExtra(MainActivity.EXTRA_OPEN_REIMBURSABLE, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val requestCode = (REQUEST_CODE_BASE - tx.id).toInt()
        val openPendingIntent = PendingIntent.getActivity(
            context,
            requestCode,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        notificationManager.notify(
            "reimbursable_${tx.id}",
            NOTIFICATION_ID,
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle(title)
                .setContentText(
                    context.getString(
                        R.string.reimbursable_reminder_text,
                        CurrencyFormatter.formatCurrency(remaining, tx.currency, maskIfHidden = false)
                    )
                )
                .setContentIntent(openPendingIntent)
                .addAction(
                    0,
                    context.getString(R.string.reimbursable_reminder_action_postpone),
                    openPendingIntent
                )
                .setAutoCancel(true)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .build()
        )
    }

    internal data class ReimbursableReminder(
        val transaction: TransactionEntity,
        val remaining: BigDecimal,
        val daysUntil: Long
    )

    companion object {
        private const val TAG = "ReimbursableReminder"
        private const val CHANNEL_ID = "reimbursable_reminders"
        private const val KEY_TRANSACTION_ID = "transaction_id"
        private const val NOTIFICATION_ID = -8
        private const val REQUEST_CODE_BASE = -2000L
        const val REIMBURSABLE_LEAD_DAYS = 3L

        private fun workName(txId: Long) = "reimbursable_reminder_$txId"

        /**
         * Computes the next fire time strictly after [now] at [dueAt]'s time of day,
         * starting no earlier than 3 days before [dueAt]'s date.
         */
        internal fun nextTriggerTime(now: ZonedDateTime, dueAt: LocalDateTime): ZonedDateTime {
            val reminderTime: LocalTime = dueAt.toLocalTime().withSecond(0).withNano(0)
            val leadStartDate = dueAt.toLocalDate().minusDays(REIMBURSABLE_LEAD_DAYS)
            val today = now.toLocalDate()
            val targetDate = if (leadStartDate.isAfter(today)) {
                leadStartDate
            } else {
                val todayCandidate = today.atTime(reminderTime).atZone(now.zone)
                if (todayCandidate.isAfter(now)) today else today.plusDays(1)
            }
            return targetDate.atTime(reminderTime).atZone(now.zone)
        }

        /** Pure eligibility filter shared with unit tests. */
        internal fun reimbursableDue(
            transactions: List<TransactionEntity>,
            linkedOffsetsByExpenseId: Map<Long, BigDecimal>,
            today: LocalDate
        ): List<ReimbursableReminder> = transactions.mapNotNull { tx ->
            if (tx.isDeleted || tx.duplicateOfId != null) return@mapNotNull null
            if (tx.transactionType != TransactionType.EXPENSE && tx.transactionType != TransactionType.CREDIT) {
                return@mapNotNull null
            }
            if (!tx.reimbursableRemind) return@mapNotNull null
            val expected = tx.reimbursableAmount ?: return@mapNotNull null
            val dueAt = tx.reimbursableDueAt ?: return@mapNotNull null
            val daysUntil = ChronoUnit.DAYS.between(today, dueAt.toLocalDate())
            if (daysUntil > REIMBURSABLE_LEAD_DAYS) return@mapNotNull null
            val offset = linkedOffsetsByExpenseId[tx.id] ?: BigDecimal.ZERO
            val remaining = (expected - offset).coerceAtLeast(BigDecimal.ZERO)
            if (remaining.signum() <= 0) return@mapNotNull null
            ReimbursableReminder(tx, remaining, daysUntil)
        }

        /** Schedules (or replaces) the next reminder for [transactionId], or cancels when [remind] is false. */
        fun schedule(context: Context, transactionId: Long, dueAt: LocalDateTime?, remind: Boolean) {
            if (!remind || dueAt == null) {
                cancel(context, transactionId)
                return
            }
            val now = ZonedDateTime.now()
            val trigger = nextTriggerTime(now, dueAt)
            val delayMillis = Duration.between(now, trigger).toMillis().coerceAtLeast(1_000L)
            val request = OneTimeWorkRequestBuilder<ReimbursableReminderWorker>()
                .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
                .setInputData(Data.Builder().putLong(KEY_TRANSACTION_ID, transactionId).build())
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(workName(transactionId), ExistingWorkPolicy.REPLACE, request)
        }

        /** Cancels any queued reminder for [transactionId]. */
        fun cancel(context: Context, transactionId: Long) {
            WorkManager.getInstance(context).cancelUniqueWork(workName(transactionId))
        }
    }
}
