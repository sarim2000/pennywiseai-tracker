package com.pennywiseai.tracker.worker

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pennywiseai.tracker.data.finbrain.FinancialBrainRepository
import com.pennywiseai.tracker.domain.finbrain.FinBrainNotificationEvaluator
import com.pennywiseai.tracker.utils.CurrencyFormatter
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.math.BigDecimal
import java.time.Duration
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

@HiltWorker
class FinancialBrainAdvisoryWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val financialBrainRepository: FinancialBrainRepository,
    private val dispatcher: FinancialBrainNotificationDispatcher
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val state = financialBrainRepository.currentState()
        if (state.isDemoMode) return Result.success()

        val snapshot = state.snapshot
        if (!snapshot.profile.enabled || !snapshot.profile.isProfileComplete) {
            return Result.success()
        }

        // Optional background enrichment (strictly zero personal/financial data leaves device).
        financialBrainRepository.refreshCityAndFxOnlineIfAllowed()

        val formatAmount: (Double) -> String = { amount ->
            CurrencyFormatter.formatCurrency(
                amount = BigDecimal.valueOf(amount),
                currencyCode = snapshot.currencyCode,
                maskIfHidden = false
            )
        }

        val criticalAlerts = FinBrainNotificationEvaluator.evaluateCriticalImmediate(
            snapshot = snapshot,
            isDemoMode = false,
            cooldownsByRule = state.cooldownsByRule,
            formatAmount = formatAmount
        )
        val advisoryAlerts = FinBrainNotificationEvaluator.evaluateScheduledAdvisory(
            snapshot = snapshot,
            isDemoMode = false,
            cooldownsByRule = state.cooldownsByRule,
            formatAmount = formatAmount
        )

        val allAlerts = criticalAlerts + advisoryAlerts
        if (allAlerts.isNotEmpty()) {
            dispatcher.dispatch(allAlerts)
            financialBrainRepository.recordAlertCooldowns(allAlerts, snapshot.asOfDate)
        }

        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "financial_brain_advisory"
        private const val ADVISORY_HOUR = 10

        internal fun nextRun(now: ZonedDateTime): ZonedDateTime {
            val today = now.toLocalDate().atTime(ADVISORY_HOUR, 0).atZone(now.zone)
            return if (today.isAfter(now)) today else now.toLocalDate().plusDays(1).atTime(ADVISORY_HOUR, 0).atZone(now.zone)
        }

        fun sync(context: Context, enabled: Boolean) {
            val workManager = WorkManager.getInstance(context)
            if (!enabled) {
                workManager.cancelUniqueWork(WORK_NAME)
                return
            }
            val now = ZonedDateTime.now()
            val request = PeriodicWorkRequestBuilder<FinancialBrainAdvisoryWorker>(1, TimeUnit.DAYS)
                .setInitialDelay(Duration.between(now, nextRun(now)))
                .build()
            workManager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
