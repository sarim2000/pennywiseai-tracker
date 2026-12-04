package com.pennywiseai.shared.domain.usecase

import androidx.room3.withReadTransaction
import androidx.room3.withWriteTransaction
import com.pennywiseai.shared.PennyWiseSharedFacade
import com.pennywiseai.shared.SharedSubscriptionItem
import com.pennywiseai.shared.data.local.SharedDatabase
import com.pennywiseai.shared.data.local.entity.SharedSubscriptionEntity
import com.pennywiseai.shared.data.util.currentTimeMillis
import com.pennywiseai.shared.domain.money.MoneyTotals
import com.pennywiseai.shared.domain.money.SubscriptionCharge
import com.pennywiseai.shared.domain.money.SubscriptionRecognition
import com.pennywiseai.shared.domain.money.SubscriptionSuggestion
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn

data class SubscriptionPaymentReview(
    val subscriptionId: Long,
    val merchantName: String,
    val previousAmountMinor: Long,
    val scheduledAt: Long,
    val charge: SubscriptionCharge
) {
    val priceChanged: Boolean get() = previousAmountMinor != charge.amountMinor
}

data class SubscriptionInsights(
    val payments: List<SubscriptionPaymentReview>,
    val suggestions: List<SubscriptionSuggestion>
)

/** Reconciles posted ledger evidence against the subscriptions in one captured profile. */
object SubscriptionAutomation {
    fun forLedger(facade: PennyWiseSharedFacade): ScopedSubscriptionAutomation =
        ScopedSubscriptionAutomation(database = { facade.ledgerScope.graph().database })

    fun nextDueAfterPayment(subscription: SharedSubscriptionItem): Long? = SubscriptionRecognition.nextDue(
        subscription.nextPaymentEpochMillis,
        subscription.billingCadence,
        subscription.billingAnchorDay,
        TimeZone.currentSystemDefault()
    )

    fun canMarkPaidNow(subscription: SharedSubscriptionItem): Boolean = subscription.direction == "EXPENSE" && SubscriptionRecognition.canMarkManuallyPaid(
        subscription.nextPaymentEpochMillis,
        subscription.lastPaidAtEpochMillis,
        subscription.billingCadence,
        currentTimeMillis(),
        TimeZone.currentSystemDefault()
    )

    fun nextExpectedIncome(subscription: SharedSubscriptionItem): Long? {
        if (subscription.direction != "INCOME" || subscription.amountMinor <= 0 ||
            !MoneyTotals.isActiveSubscription(subscription.state)
        ) return null
        val zone = TimeZone.currentSystemDefault()
        val today = SubscriptionRecognition.day(currentTimeMillis(), zone)
        return SubscriptionRecognition.expectedIncomeDate(
            subscription.nextPaymentEpochMillis, subscription.billingCadence, subscription.billingAnchorDay, today, zone
        )?.atStartOfDayIn(zone)?.toEpochMilliseconds()
    }
}

class ScopedSubscriptionAutomation internal constructor(
    private val database: () -> SharedDatabase,
    private val clock: () -> Long = ::currentTimeMillis
) {
    @Throws(Exception::class)
    suspend fun reconcile(): Int {
        val db = database()
        val dao = db.subscriptionDao()
        if (dao.list().none { it.isExpense && it.automaticallyMatch && it.state.equals("ACTIVE", ignoreCase = true) }) return 0
        return db.withWriteTransaction {
            val now = clock()
            val zone = TimeZone.currentSystemDefault()
            val subscriptions = dao.list().toMutableList()
            val charges = dao.recentPostedCharges(SubscriptionRecognition.lookbackStart(now, zone), now)
            var paid = 0
            subscriptions.indices.forEach { index ->
                val subscription = subscriptions[index]
                if (subscription.automaticallyMatch) {
                    val charge = SubscriptionRecognition.reviewablePayment(subscription, subscriptions, charges, zone)?.takeIf {
                        it.amountMinor == subscription.amountMinor
                    }
                    if (charge != null) {
                        val updated = afterPayment(subscription, charge, zone, now, updatePrice = false)
                        dao.update(updated)
                        subscriptions[index] = updated
                        paid++
                    }
                }
            }
            paid
        }
    }

    @Throws(Exception::class)
    suspend fun insights(): SubscriptionInsights {
        val db = database()
        return db.withReadTransaction {
            val now = clock()
            val zone = TimeZone.currentSystemDefault()
            val dao = db.subscriptionDao()
            val subscriptions = dao.list()
            val charges = dao.recentPostedCharges(SubscriptionRecognition.lookbackStart(now, zone), now)
            val reviews = subscriptions.mapNotNull { bill ->
                val due = bill.nextPaymentEpochMillis ?: return@mapNotNull null
                val charge = SubscriptionRecognition.reviewablePayment(bill, subscriptions, charges, zone) ?: return@mapNotNull null
                SubscriptionPaymentReview(bill.id, bill.merchantName, bill.amountMinor, due, charge)
            }
            SubscriptionInsights(
                reviews,
                SubscriptionRecognition.suggestions(charges, subscriptions, zone, SubscriptionRecognition.day(now, zone))
            )
        }
    }

    /** The caller explicitly chooses whether to adopt the detected price. Both paths settle this cycle. */
    @Throws(CancellationException::class)
    suspend fun confirm(review: SubscriptionPaymentReview, updatePrice: Boolean): String? = protect {
        val db = database()
        db.withWriteTransaction {
            val now = clock()
            val zone = TimeZone.currentSystemDefault()
            val dao = db.subscriptionDao()
            val all = dao.list()
            val bill = requireNotNull(all.firstOrNull { it.id == review.subscriptionId }) { "This subscription was deleted." }
            require(bill.nextPaymentEpochMillis == review.scheduledAt && bill.amountMinor == review.previousAmountMinor) {
                "This subscription changed. Review the current payment."
            }
            val charges = dao.recentPostedCharges(SubscriptionRecognition.lookbackStart(now, zone), now)
            val evidence = SubscriptionRecognition.reviewablePayment(bill, all, charges, zone)
            require(evidence == review.charge) { "This payment changed or is ambiguous. Review the posted charges." }
            dao.update(afterPayment(bill, review.charge, zone, now, updatePrice))
        }
    }

    /** A confirmed suggestion creates the subscription only. The original charges remain ledger history. */
    @Throws(CancellationException::class)
    suspend fun track(suggestion: SubscriptionSuggestion): String? = protect {
        val db = database()
        db.withWriteTransaction {
            val now = clock()
            val zone = TimeZone.currentSystemDefault()
            val dao = db.subscriptionDao()
            val existing = dao.list()
            val current = SubscriptionRecognition.suggestions(
                dao.recentPostedCharges(SubscriptionRecognition.lookbackStart(now, zone), now), existing, zone, SubscriptionRecognition.day(now, zone)
            ).firstOrNull { it.key == suggestion.key }
            require(current == suggestion) { "This suggestion changed or is already tracked. Review the current subscriptions." }
            val charge = suggestion.latest
            dao.upsert(
                SharedSubscriptionEntity(
                    merchantName = charge.merchantName,
                    amountMinor = charge.amountMinor,
                    nextPaymentEpochMillis = suggestion.nextDueEpochMillis,
                    bankName = charge.bankName,
                    accountLast4 = charge.accountLast4,
                    category = charge.category,
                    currency = charge.currency,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                    billingCadence = suggestion.cadence,
                    billingAnchorDay = suggestion.anchorDay,
                    lastPaidAtEpochMillis = charge.occurredAtEpochMillis
                )
            )
        }
    }

    private fun afterPayment(
        bill: SharedSubscriptionEntity,
        charge: SubscriptionCharge,
        zone: TimeZone,
        now: Long,
        updatePrice: Boolean
    ): SharedSubscriptionEntity {
        val next = requireNotNull(SubscriptionRecognition.nextDue(bill, zone)) { "Choose a billing cycle first." }
        return bill.copy(
            amountMinor = if (updatePrice) charge.amountMinor else bill.amountMinor,
            nextPaymentEpochMillis = next,
            lastPaidAtEpochMillis = charge.occurredAtEpochMillis,
            updatedAtEpochMillis = maxOf(now, bill.updatedAtEpochMillis + 1)
        )
    }

    private suspend fun protect(action: suspend () -> Unit): String? = try {
        action()
        null
    } catch (exception: CancellationException) {
        throw exception
    } catch (invalid: IllegalArgumentException) {
        invalid.message ?: "Couldn’t update this subscription."
    } catch (_: Exception) {
        "Couldn’t save this subscription. Try again."
    }
}
