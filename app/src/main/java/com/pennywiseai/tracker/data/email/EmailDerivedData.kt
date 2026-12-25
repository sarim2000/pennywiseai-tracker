package com.pennywiseai.tracker.data.email

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import com.pennywiseai.tracker.data.database.dao.RefundLinkDao
import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.entity.RefundLinkEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import java.math.BigDecimal
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Knows what came from the user's email, so that nothing derived from it leaves the phone through
 * our own servers: Google's Limited Use rules cover figures worked out from Gmail data too, not only
 * its text. AI access reads through [guard].
 *
 * Read the data first and the guard after it: an email booked in between is then known to the guard.
 */
@Singleton
class EmailDerivedData @Inject constructor(
    @ApplicationContext private val context: Context,
    private val transactions: TransactionDao,
    private val refundLinks: RefundLinkDao,
) {
    /**
     * Email reading was turned on. Never cleared: balances, subscriptions and budget history it
     * changed outlive a disconnect and "delete all transactions", and nothing marks them.
     */
    suspend fun markUsed() = context.markEmailUsed()

    suspend fun guard(): EmailGuard {
        val rows = transactions.getAllFromSendersOrAddresses(BankEmailSenders.aliases)
        // Rows can also come from another phone's backup: remember them past a delete all.
        if (rows.isNotEmpty()) markUsed()
        return EmailGuard(context.wasEmailUsed(), rows, if (rows.isEmpty()) emptyList() else refundLinks.getAllLinks())
    }
}

private val USED = booleanPreferencesKey("ever_used")

// Also written into a backup and read from one: it can carry balances email moved to another phone.
internal suspend fun Context.markEmailUsed() {
    gmailSettings.edit { it[USED] = true }
}

internal suspend fun Context.wasEmailUsed(): Boolean = gmailSettings.data.first()[USED] == true

/** What to keep on the phone, given every row read from email ([emailRows], deleted ones included). */
class EmailGuard(used: Boolean, emailRows: List<TransactionEntity>, refundLinks: List<RefundLinkEntity> = emptyList()) {

    /**
     * Whether email was ever read. Balances, budget spending and subscriptions carry no trace of
     * what moved them, so they are withheld as a whole once this is true.
     */
    val active = used || emailRows.isNotEmpty()

    private val ids = emailRows.mapTo(HashSet()) { it.id }
    private val pairs = emailRows.mapNotNullTo(HashSet()) { it.transferPairId }
    private val payments = emailRows.mapTo(HashSet(), ::payment)

    // Money back that came from, or went to, an email row: taken off the other side's total again.
    private val moneyBack: Map<Long, BigDecimal> = run {
        val live = emailRows.filterNot { it.isDeleted }.mapTo(HashSet()) { it.id }
        refundLinks.filter { it.purchaseId in live || it.refundId in live }
            .flatMap { listOf(it.purchaseId to it.amount, it.refundId to it.amount) }
            .groupingBy { it.first }.fold(BigDecimal.ZERO) { sum, link -> sum + link.second }
    }

    /**
     * Whether [t] came from email: read from one, paired with one as a transfer, or, with no message
     * of its own, a copy of one or a row the app worked out from figures email may have changed.
     */
    fun hides(t: TransactionEntity): Boolean =
        BankEmailSenders.isEmailSender(t.smsSender) || t.id in ids ||
            (t.transferPairId != null && t.transferPairId in pairs) ||
            (active && t.smsSender == null && (payment(t) in payments || APP_MADE.any(t.transactionHash::startsWith)))

    /** [rows] without the ones that came from email, and without what email added to the rest. */
    fun visible(rows: List<TransactionEntity>): List<TransactionEntity> =
        if (!active) rows else rows.filterNot(::hides).map { t ->
            val back = moneyBack[t.id]
            t.copy(
                refundedTotal = t.refundedTotal.less(back),
                refundLinkedTotal = t.refundLinkedTotal.less(back),
                // The part of a repayment capped at what was owed, which an email's split bill can set:
                // without it the whole payment counts as the loan.
                loanContribution = null,
            )
        }

    private fun BigDecimal?.less(back: BigDecimal?): BigDecimal? =
        if (this == null || back == null) this else (this - back).takeIf { it.signum() > 0 }

    private companion object {
        /** Hash prefixes of rows the app fills in itself: a balance's gap, a subscription's payment, a loan's repayment. */
        val APP_MADE = listOf("manual_balance_adjustment_", "subpay-", "autopay-", "loan_repayment_")

        /** What a duplicate, or a recurring entry made from a payment, keeps of it. */
        fun payment(t: TransactionEntity) =
            Triple(t.merchantName.trim().lowercase(), t.amount.stripTrailingZeros(), t.currency)
    }
}
