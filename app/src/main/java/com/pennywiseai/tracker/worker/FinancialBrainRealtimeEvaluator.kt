package com.pennywiseai.tracker.worker

import com.pennywiseai.tracker.data.finbrain.FinancialBrainRepository
import com.pennywiseai.tracker.domain.finbrain.FinBrainNotificationEvaluator
import com.pennywiseai.tracker.utils.CurrencyFormatter
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.math.BigDecimal
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Evaluates Critical Financial Brain alerts right after live transactions or balance changes.
 * Skipped during Demo Mode, incomplete setup, or when Financial Brain / Critical alerts are off.
 */
@Singleton
class FinancialBrainRealtimeEvaluator @Inject constructor(
    private val financialBrainRepository: FinancialBrainRepository,
    private val dispatcher: FinancialBrainNotificationDispatcher
) {
    private val evaluationMutex = Mutex()

    suspend fun evaluateAndNotifyIfNeeded() {
        evaluationMutex.withLock {
            val state = financialBrainRepository.currentState()
            if (state.isDemoMode) return
            val snapshot = state.snapshot
            if (!snapshot.profile.enabled || !snapshot.profile.isProfileComplete) return

            val alerts = FinBrainNotificationEvaluator.evaluateCriticalImmediate(
                snapshot = snapshot,
                isDemoMode = false,
                cooldownsByRule = state.cooldownsByRule,
                formatAmount = { amount ->
                    CurrencyFormatter.formatCurrency(
                        amount = BigDecimal.valueOf(amount),
                        currencyCode = snapshot.currencyCode,
                        maskIfHidden = false
                    )
                }
            )
            if (alerts.isEmpty()) return

            dispatcher.dispatch(alerts)
            financialBrainRepository.recordAlertCooldowns(alerts, snapshot.asOfDate)
        }
    }
}
