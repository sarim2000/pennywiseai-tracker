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
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pennywiseai.tracker.MainActivity
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.dao.CategoryDao
import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.entity.SubscriptionDirection
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionState
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.SubscriptionRepository
import com.pennywiseai.tracker.domain.spending.CardBill
import com.pennywiseai.tracker.domain.spending.CardBillsLoader
import com.pennywiseai.tracker.domain.spending.RecurringCharge
import com.pennywiseai.tracker.receiver.BillReminderActionReceiver
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.bidiIsolate
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first
import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit

/**
 * The morning heads-up for a bill due tomorrow: one notification per active
 * expense subscription, with "Mark paid" and "Skip this time" actions so the
 * schedule stays right without opening the app. A bill the bank reports paying
 * (one created from a mandate SMS, or one an SMS charge already paid) gets the heads-up without
 * them: its SMS marks it paid, and a manual payment on top would count it twice. Users silence it from the system's
 * notification settings (channel "Bill reminders"). A credit card's entered bill gets the same heads-up
 * three days and one day before its due date, until its payments cover it. It is also the daily run that asks about a
 * trip with no end date ([TripNudgeChecker]).
 */
@HiltWorker
class BillReminderWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val subscriptionRepository: SubscriptionRepository,
    private val transactionDao: TransactionDao,
    private val categoryDao: CategoryDao,
    private val tripNudgeChecker: TripNudgeChecker,
    private val accountBalanceRepository: AccountBalanceRepository,
    private val cardBillsLoader: CardBillsLoader,
    private val ignoredAccountsStore: IgnoredAccountsStore
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        // Pin the next run back to 9 AM local, as DailySummaryWorker does for 9 PM.
        runCatching {
            WorkManager.getInstance(applicationContext).updateWork(
                PeriodicWorkRequestBuilder<BillReminderWorker>(1, TimeUnit.DAYS)
                    .setId(id)
                    .setNextScheduleTimeOverride(nextRun(ZonedDateTime.now()).toInstant().toEpochMilli())
                    .build()
            )
        }

        val context = applicationContext
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return Result.success()
        // The same morning run also asks whether a trip with no end date is still on.
        runCatching { tripNudgeChecker.check() }.onFailure { Log.e(TAG, "Trip nudge check failed", it) }
        // Recurring income added by hand is stored as EXPENSE today; its category
        // still says income, so it isn't reminded (or booked) as a bill.
        val due = dueTomorrow(subscriptionRepository.getActiveSubscriptions().first(), LocalDate.now())
            .filterNot { sub -> sub.category?.let { categoryDao.getCategoryByName(it)?.isIncome } == true }
        val today = LocalDate.now()
        // A failed card read must not cost the subscription reminders below.
        val cardBills = runCatching {
            val ignored = ignoredAccountsStore.keys()
            val cards = accountBalanceRepository.getAllLatestBalancesOnce()
                .filter { it.isCreditCard && !IgnoredAccountsStore.isIgnored(ignored, it.bankName, it.accountLast4) }
            cardBillsDue(cardBillsLoader.observe(cards, today).first().mapNotNull { it.bill }, today)
        }
            .onFailure { Log.e(TAG, "Card bill check failed", it) }
            .getOrDefault(emptyList())
        if (due.isEmpty() && cardBills.isEmpty()) return Result.success()

        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.bill_reminder_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply { description = context.getString(R.string.bill_reminder_channel_description) }
        )
        due.forEach { sub ->
            val notificationId = notificationId(sub.id)
            val dueDate = sub.nextPaymentDate ?: return@forEach
            // Paid by a bank debit or a transfer the bank reports: its SMS records
            // the payment, so a manual one would count it twice. A mandate shows
            // as its UMN or, for parsers that have none (HDFC, Federal), the SMS
            // it was created from; a manual bill keeps notes there instead, told
            // apart the way the Subscriptions screen does ("Manual Entry").
            val paidBySms = sub.umn != null ||
                (sub.smsBody != null && sub.bankName != "Manual Entry") ||
                transactionDao.getBankChargedRecurringMerchants(sub.currency).any { RecurringCharge.sameMerchant(it, sub.merchantName) }
            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(R.string.bill_reminder_title, context.bidiIsolate(sub.merchantName)))
                .setContentText(
                    context.getString(
                        R.string.bill_reminder_text,
                        CurrencyFormatter.formatCurrency(sub.amount, sub.currency, maskIfHidden = false),
                        cycleLabel(context, sub.billingCycle)
                    )
                )
                .setContentIntent(
                    PendingIntent.getActivity(
                        context,
                        notificationId,
                        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                )
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                // Figures stay off the lock screen, like the other alerts (#734).
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            if (!paidBySms) {
                builder
                    .addAction(
                        0,
                        context.getString(R.string.bill_reminder_action_paid),
                        BillReminderActionReceiver.actionIntent(context, BillReminderActionReceiver.ACTION_PAID, sub.id, dueDate, notificationId)
                    )
                    .addAction(
                        0,
                        context.getString(R.string.bill_reminder_action_skip),
                        BillReminderActionReceiver.actionIntent(context, BillReminderActionReceiver.ACTION_SKIP, sub.id, dueDate, notificationId)
                    )
            }
            notificationManager.notify(notificationId, builder.build())
        }
        // No actions: the payment SMS lowers what's left, and a paid-off bill is no longer reminded.
        cardBills.forEach { bill ->
            // Tagged with the card's full identity, so two cards never share a notification.
            val tag = "${bill.bankName}_${bill.accountLast4}"
            val days = ChronoUnit.DAYS.between(today, bill.dueDate).toInt()
            val label = context.bidiIsolate(bill.label)
            notificationManager.notify(
                tag,
                CARD_NOTIFICATION_ID,
                NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(
                        if (days == 1) context.getString(R.string.bill_reminder_card_title_tomorrow, label)
                        else context.resources.getQuantityString(R.plurals.bill_reminder_card_title_days, days, label, days)
                    )
                    .setContentText(CurrencyFormatter.formatCurrency(bill.remaining, bill.currency, maskIfHidden = false))
                    .setContentIntent(
                        PendingIntent.getActivity(
                            context,
                            CARD_NOTIFICATION_ID,
                            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                        )
                    )
                    .setAutoCancel(true)
                    // Alerts each time: the day-before reminder replaces the three-day one and must still sound.
                    .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                    .build()
            )
        }
        return Result.success()
    }

    companion object {
        private const val TAG = "BillReminderWorker"
        private const val WORK_NAME = "bill_reminders"
        private const val CHANNEL_ID = "bill_reminders"
        private const val REMINDER_HOUR = 9
        /** Card reminders share this id and differ by tag (the card). */
        private const val CARD_NOTIFICATION_ID = -7
        private val CARD_REMINDER_DAYS = setOf(1L, 3L)

        /**
         * One id per subscription so a re-run replaces rather than stacks. Negative
         * and below the fixed ids (-2, -3): transaction alerts use the transaction id.
         */
        fun notificationId(subscriptionId: Long): Int = (-1000L - subscriptionId).toInt()

        /** Unpaid card bills due in three days or tomorrow as of [today]. */
        internal fun cardBillsDue(bills: List<CardBill>, today: LocalDate): List<CardBill> =
            bills.filter { !it.isRetired && ChronoUnit.DAYS.between(today, it.dueDate) in CARD_REMINDER_DAYS }

        /** Active expense subscriptions whose next payment falls on the day after [today]. */
        internal fun dueTomorrow(subscriptions: List<SubscriptionEntity>, today: LocalDate): List<SubscriptionEntity> {
            val tomorrow = today.plusDays(1)
            return subscriptions.filter {
                it.state == SubscriptionState.ACTIVE &&
                    it.direction == SubscriptionDirection.EXPENSE &&
                    it.nextPaymentDate == tomorrow
            }
        }

        /** The next local 9 AM strictly after [now]; zone-aware, so DST shifts keep it at 9 AM. */
        internal fun nextRun(now: ZonedDateTime): ZonedDateTime {
            val today = now.toLocalDate().atTime(REMINDER_HOUR, 0).atZone(now.zone)
            return if (today.isAfter(now)) today else now.toLocalDate().plusDays(1).atTime(REMINDER_HOUR, 0).atZone(now.zone)
        }

        /** Billing cycles are stored as English keys; only the label is translated. */
        private fun cycleLabel(context: Context, cycle: String): String = when (cycle) {
            "Monthly" -> context.getString(R.string.add_sub_cycle_monthly)
            "Quarterly" -> context.getString(R.string.add_sub_cycle_quarterly)
            "Semi-Annual" -> context.getString(R.string.add_sub_cycle_semi_annual)
            "Annual" -> context.getString(R.string.add_sub_cycle_annual)
            "Weekly" -> context.getString(R.string.add_sub_cycle_weekly)
            else -> cycle
        }

        /** Daily at 9 AM local. KEEP so re-enqueuing on every app start doesn't reset the schedule. */
        // ponytail: WorkManager, not an exact alarm: under Doze the reminder can land a little after 9 AM.
        fun enqueuePeriodic(context: Context) {
            val now = ZonedDateTime.now()
            val request = PeriodicWorkRequestBuilder<BillReminderWorker>(1, TimeUnit.DAYS)
                .setInitialDelay(Duration.between(now, nextRun(now)))
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
