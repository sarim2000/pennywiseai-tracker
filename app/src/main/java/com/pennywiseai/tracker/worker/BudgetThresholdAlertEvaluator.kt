package com.pennywiseai.tracker.worker

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.pennywiseai.tracker.MainActivity
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.BudgetGroupRepository
import com.pennywiseai.tracker.data.repository.BudgetGroupSpending
import com.pennywiseai.tracker.notification.AppNotificationChannels
import com.pennywiseai.tracker.utils.CurrencyFormatter
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class BudgetThresholdAlertEvaluator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val budgetGroupRepository: BudgetGroupRepository,
    private val userPreferencesRepository: UserPreferencesRepository
) {
    data class BudgetAlertDecision(
        val budgetId: Long,
        val budgetName: String,
        val totalBudget: BigDecimal,
        val totalActual: BigDecimal,
        val remaining: BigDecimal,
        val percentageUsed: Float,
        val type: AlertType,
        val cycleKey: String,
        val windowKey: String
    ) {
        enum class AlertType { WARNING, EXCEEDED }
    }

    suspend fun evaluateAndNotify() {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return

        val isEnabled = userPreferencesRepository.budgetThresholdAlertEnabled.first()
        if (!isEnabled) return

        val safePercent = userPreferencesRepository.budgetThresholdPercent.first().toFloat()
        val baseCurrency = userPreferencesRepository.baseCurrency.first()
        val now = LocalDate.now()
        val ym = YearMonth.from(now)

        val summary = try {
            budgetGroupRepository.getGroupSpending(ym.year, ym.monthValue, baseCurrency).first()
        } catch (_: Exception) {
            return
        }

        val decisions = evaluateAlerts(summary.groups, safePercent) { key ->
            userPreferencesRepository.isBudgetCycleNotified(key)
        }

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        for (decision in decisions) {
            val notificationId = NOTIFICATION_BASE_ID + (decision.budgetId % 50000).toInt()
            when (decision.type) {
                BudgetAlertDecision.AlertType.EXCEEDED -> {
                    val excess = (decision.totalActual - decision.totalBudget).max(BigDecimal.ZERO)
                    val title = context.getString(
                        R.string.notif_budget_exceeded_title,
                        decision.budgetName
                    )
                    val body = context.getString(
                        R.string.notif_budget_exceeded_body,
                        CurrencyFormatter.formatCurrency(decision.totalActual, baseCurrency, maskIfHidden = false),
                        String.format("%.0f", decision.percentageUsed),
                        CurrencyFormatter.formatCurrency(decision.totalBudget, baseCurrency, maskIfHidden = false),
                        CurrencyFormatter.formatCurrency(excess, baseCurrency, maskIfHidden = false)
                    )
                    postNotification(nm, notificationId, title, body)
                    userPreferencesRepository.markBudgetCycleNotified(decision.cycleKey)
                    userPreferencesRepository.markBudgetCycleNotified("${decision.budgetId}_${decision.windowKey}_warning")
                }
                BudgetAlertDecision.AlertType.WARNING -> {
                    val title = context.getString(
                        R.string.notif_budget_warning_title,
                        decision.budgetName,
                        String.format("%.0f", decision.percentageUsed)
                    )
                    val body = context.getString(
                        R.string.notif_budget_warning_body,
                        CurrencyFormatter.formatCurrency(decision.totalActual, baseCurrency, maskIfHidden = false),
                        CurrencyFormatter.formatCurrency(decision.totalBudget, baseCurrency, maskIfHidden = false),
                        String.format("%.0f", decision.percentageUsed),
                        CurrencyFormatter.formatCurrency(decision.remaining, baseCurrency, maskIfHidden = false)
                    )
                    postNotification(nm, notificationId, title, body)
                    userPreferencesRepository.markBudgetCycleNotified(decision.cycleKey)
                }
            }
        }
    }

    private fun postNotification(
        nm: NotificationManager,
        notificationId: Int,
        title: String,
        body: String
    ) {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_OPEN_BUDGETS, true)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, AppNotificationChannels.CHANNEL_BUDGET_ALERTS)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .build()

        try {
            nm.notify(notificationId, notification)
        } catch (_: SecurityException) {
            // Permission revoked concurrently
        }
    }

    companion object {
        const val NOTIFICATION_BASE_ID = 200_000

        internal fun evaluateAlerts(
            groups: List<BudgetGroupSpending>,
            safePercent: Float,
            isNotified: suspend (key: String) -> Boolean
        ): List<BudgetAlertDecision> = kotlinx.coroutines.runBlocking {
            val decisions = mutableListOf<BudgetAlertDecision>()
            for (groupSpending in groups) {
                val budget = groupSpending.group.budget
                val totalBudget = groupSpending.totalBudget
                if (totalBudget <= BigDecimal.ZERO) continue

                val pctUsed = groupSpending.percentageUsed
                val windowKey = groupSpending.windowStart.toString()
                val warningKey = "${budget.id}_${windowKey}_warning"
                val exceededKey = "${budget.id}_${windowKey}_exceeded"

                if (pctUsed >= 100f) {
                    if (!isNotified(exceededKey)) {
                        decisions.add(
                            BudgetAlertDecision(
                                budgetId = budget.id,
                                budgetName = budget.name,
                                totalBudget = totalBudget,
                                totalActual = groupSpending.totalActual,
                                remaining = groupSpending.remaining.max(BigDecimal.ZERO),
                                percentageUsed = pctUsed,
                                type = BudgetAlertDecision.AlertType.EXCEEDED,
                                cycleKey = exceededKey,
                                windowKey = windowKey
                            )
                        )
                    }
                } else if (pctUsed >= safePercent) {
                    if (!isNotified(warningKey)) {
                        decisions.add(
                            BudgetAlertDecision(
                                budgetId = budget.id,
                                budgetName = budget.name,
                                totalBudget = totalBudget,
                                totalActual = groupSpending.totalActual,
                                remaining = groupSpending.remaining.max(BigDecimal.ZERO),
                                percentageUsed = pctUsed,
                                type = BudgetAlertDecision.AlertType.WARNING,
                                cycleKey = warningKey,
                                windowKey = windowKey
                            )
                        )
                    }
                }
            }
            decisions
        }
    }
}
