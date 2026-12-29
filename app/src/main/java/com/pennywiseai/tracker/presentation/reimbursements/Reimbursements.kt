package com.pennywiseai.tracker.presentation.reimbursements

import com.pennywiseai.tracker.data.database.entity.ReimbursementStatus
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.rules.MoneyBack
import com.pennywiseai.tracker.utils.Money
import com.pennywiseai.tracker.utils.sumByCurrency

/*
 * Paid back (#1389, #1525): money paid out that someone pays back. A purchase waits
 * (PENDING) until nothing is left on it; the money linked back to it comes off its
 * spending, in its month. REIMBURSED with no link is a label for money paid back
 * outside the app: it doesn't change totals.
 */

/** What's still to come back on the waiting rows, one total per currency, never summed across them. */
fun pendingByCurrency(rows: List<TransactionEntity>): Map<String, Money> =
    rows.filter { it.reimbursementStatus == ReimbursementStatus.PENDING }
        .sumByCurrency({ it.currency }, { MoneyBack.leftOn(it) })
