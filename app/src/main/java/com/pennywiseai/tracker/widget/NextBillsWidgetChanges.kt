package com.pennywiseai.tracker.widget

import android.content.Context
import androidx.glance.appwidget.GlanceAppWidgetManager
import com.pennywiseai.tracker.domain.spending.UpcomingPaymentsLoader
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.withContext
import java.time.LocalDate
import javax.inject.Inject

class NextBillsWidgetChanges @Inject constructor(
    @ApplicationContext private val context: Context,
    private val upcomingPaymentsLoader: dagger.Lazy<UpcomingPaymentsLoader>,
) {
    suspend fun watch() {
        withContext(Dispatchers.Default) {
            if (GlanceAppWidgetManager(context).getGlanceIds(NextBillsWidget::class.java).isEmpty()) return@withContext
            val today = LocalDate.now()
            upcomingPaymentsLoader.get()
                .observe(today, today.plusDays(NextBillsWidgetUpdateWorker.LOOKAHEAD_DAYS), includeOverdue = true)
                .distinctUntilChanged().drop(1)
                .collect { NextBillsWidgetUpdateWorker.enqueueOneShot(context) }
        }
    }
}
