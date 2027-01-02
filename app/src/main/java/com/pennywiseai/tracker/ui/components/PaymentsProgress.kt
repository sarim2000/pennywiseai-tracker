package com.pennywiseai.tracker.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.domain.spending.RecurringCharge
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter

/** "3 of 12 paid · ₹4,500 left · ends Sep 2027" for a plan with an end (#1061), null for one that keeps renewing. The amount goes without [withLeft]. */
@Composable
internal fun paymentsProgress(subscription: SubscriptionEntity, withLeft: Boolean = true): String? {
    val total = subscription.totalPayments ?: return null
    val left = RecurringCharge.amountLeft(subscription) ?: return null
    val progress = if (withLeft) {
        stringResource(
            R.string.subscriptions_payments_progress,
            subscription.paymentsMade,
            total,
            CurrencyFormatter.formatCurrency(left, subscription.currency)
        )
    } else {
        stringResource(R.string.subscriptions_payments_count, subscription.paymentsMade, total)
    }
    val ends = RecurringCharge.lastPaymentMonth(subscription) ?: return progress
    return stringResource(R.string.subscriptions_progress_ends, progress, ends.format(AppDates.pattern("MMM yyyy")))
}
