package com.pennywiseai.tracker.widget

import android.content.Context
import android.util.Log
import androidx.glance.appwidget.updateAll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * One call to refresh every widget that renders transaction-derived data.
 */
object WidgetRefresher {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun refreshTransactionWidgets(context: Context) {
        RecentTransactionsWidgetUpdateWorker.enqueueOneShot(context)
        CategoryPieWidgetUpdateWorker.enqueueOneShot(context)
        BudgetWidgetUpdateWorker.enqueueOneShot(context)
        GoalWidgetUpdateWorker.enqueueOneShot(context)
        NextBillsWidgetUpdateWorker.enqueueOneShot(context)
    }

    fun refreshTrackingCheckup(context: Context) {
        val app = context.applicationContext
        recheckTrackingAccess()
        scope.launch {
            try {
                TrackingCheckupWidget().updateAll(app)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("WidgetRefresher", "Couldn't redraw the tracking check-up widget", e)
            }
        }
    }
}
