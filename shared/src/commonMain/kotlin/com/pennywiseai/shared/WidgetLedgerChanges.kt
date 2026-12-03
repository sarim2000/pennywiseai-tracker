package com.pennywiseai.shared

import com.pennywiseai.shared.data.SharedDataGraph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** A host app observes changes while it is active. Widgets read the host's snapshot only. */
object WidgetLedgerChanges {
    fun observe(onChange: () -> Unit): WidgetLedgerObservation = observe(SharedDataGraph.activeProfileId(), onChange)

    fun observe(profileId: String, onChange: () -> Unit): WidgetLedgerObservation {
        val scope = SharedDataGraph.scope(profileId)
        val job = CoroutineScope(Dispatchers.Default).launch {
            try {
                if (!scope.available) return@launch
                scope.graph().database.invalidationTracker.createFlow(
                    "shared_transactions",
                    "shared_budgets",
                    "shared_budget_categories",
                    "shared_category_budget_limits",
                    "shared_categories",
                    "shared_account_balances",
                    "shared_cards",
                    "shared_card_statement_payments",
                    "shared_transaction_splits",
                    "shared_bill_shares",
                    "shared_loans",
                    "shared_loan_payments",
                    "shared_goals",
                    "shared_goal_contributions",
                    "shared_subscriptions"
                ).collect { onChange() }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                // An erased or unavailable ledger produces no extension snapshots.
            }
        }
        return WidgetLedgerObservation(job)
    }
}

class WidgetLedgerObservation internal constructor(private val job: Job) {
    fun cancel() = job.cancel()
}
