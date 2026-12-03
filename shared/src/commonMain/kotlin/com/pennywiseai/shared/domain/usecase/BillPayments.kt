package com.pennywiseai.shared.domain.usecase

import com.pennywiseai.shared.PennyWiseSharedFacade
import com.pennywiseai.shared.SharedSubscriptionItem
import com.pennywiseai.shared.data.SharedDataGraph
import com.pennywiseai.shared.data.SharedLedgerScope
import com.pennywiseai.shared.data.util.currentTimeMillis
import kotlinx.coroutines.CancellationException

/** Records a payment the user already made and optionally advances its bill. */
object BillPayments {
    fun forProfile(profileId: String): ScopedBillPayments =
        ScopedBillPayments(SharedDataGraph.scope(profileId))

    fun forLedger(facade: PennyWiseSharedFacade): ScopedBillPayments =
        ScopedBillPayments(facade.ledgerScope)

    suspend fun complete(subscription: SharedSubscriptionItem, nextDueEpochMillis: Long?, logExpense: Boolean): Boolean =
        forProfile(SharedDataGraph.activeProfileId()).complete(subscription, nextDueEpochMillis, logExpense)
}

class ScopedBillPayments internal constructor(private val scope: SharedLedgerScope) {
    private val graph get() = scope.graph()

    suspend fun complete(subscription: SharedSubscriptionItem, nextDueEpochMillis: Long?, logExpense: Boolean): Boolean {
        val due = subscription.nextPaymentEpochMillis ?: return false
        return try {
            graph.database.ledgerDao().completeBill(
                id = subscription.id,
                expectedDue = due,
                nextDue = nextDueEpochMillis,
                confirmedAmount = subscription.amountMinor,
                confirmedCurrency = subscription.currency,
                logExpense = logExpense,
                now = currentTimeMillis()
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            false
        }
    }
}
