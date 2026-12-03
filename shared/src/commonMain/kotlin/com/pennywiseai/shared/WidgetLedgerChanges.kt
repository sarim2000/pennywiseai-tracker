package com.pennywiseai.shared

import com.pennywiseai.shared.data.SharedDataGraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** A host app observes changes while it is active. Widgets read the host's snapshot only. */
object WidgetLedgerChanges {
    fun observe(onChange: () -> Unit): WidgetLedgerObservation {
        val job = CoroutineScope(Dispatchers.Default).launch {
            SharedDataGraph.getInstance().database.invalidationTracker.createFlow(
                "shared_transactions",
                "shared_budgets",
                "shared_budget_categories",
                "shared_category_budget_limits",
                "shared_transaction_splits",
                "shared_goals",
                "shared_goal_contributions",
                "shared_subscriptions"
            ).collect { onChange() }
        }
        return WidgetLedgerObservation(job)
    }
}

class WidgetLedgerObservation internal constructor(private val job: Job) {
    fun cancel() = job.cancel()
}
