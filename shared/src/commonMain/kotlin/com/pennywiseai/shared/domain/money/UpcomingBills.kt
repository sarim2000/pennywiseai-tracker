package com.pennywiseai.shared.domain.money

import com.pennywiseai.shared.SharedSubscriptionItem

/** An active subscription's next payment, on or before the end of the window. */
data class UpcomingBill(
    val subscriptionId: Long,
    val merchantName: String,
    val amountMinor: Long,
    val currency: String,
    val dueEpochMillis: Long,
    /** Due before the window starts (before today) and not moved on since. */
    val isOverdue: Boolean,
)

/**
 * The bills Home lists: [bills] by due date, overdue first, and what they come to, a
 * figure per currency ([totals], never added across them). [undatedCount] is the active
 * subscriptions with no next payment date, which can't be placed and are left out.
 */
data class UpcomingBills(
    val bills: List<UpcomingBill>,
    val totals: List<CurrencyTotal>,
    val undatedCount: Int,
) {
    companion object {
        /**
         * The active subscriptions of [subscriptions] due before [window]'s end, overdue
         * ones (due before its start) included and flagged. The caller passes the window,
         * from the start of today in the device calendar. A subscription stores one next
         * date and no billing cycle, so each one is listed once, at that date, for its
         * stored amount: no later payments are guessed.
         */
        fun from(subscriptions: List<SharedSubscriptionItem>, window: SpendingPeriod): UpcomingBills {
            val active = subscriptions.filter { it.direction == "EXPENSE" && MoneyTotals.isActiveSubscription(it.state) }
            val bills = active
                .mapNotNull { sub ->
                    val due = sub.nextPaymentEpochMillis ?: return@mapNotNull null
                    if (due >= window.endEpochMillis) return@mapNotNull null
                    UpcomingBill(
                        subscriptionId = sub.id,
                        merchantName = sub.merchantName,
                        amountMinor = sub.amountMinor,
                        currency = sub.currency,
                        dueEpochMillis = due,
                        isOverdue = due < window.startEpochMillis,
                    )
                }
                .sortedWith(compareBy<UpcomingBill> { it.dueEpochMillis }.thenBy { it.merchantName.lowercase() })
            val totals = bills.groupBy { it.currency }
                .map { (currency, list) -> CurrencyTotal(currency, list.sumOf { it.amountMinor }) }
            return UpcomingBills(bills, totals, active.count { it.nextPaymentEpochMillis == null })
        }
    }
}
