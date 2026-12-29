package com.pennywiseai.tracker.domain.spending

import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import java.math.BigDecimal
import java.math.MathContext

/**
 * The part of this bill that is yours: the fixed share (never above the bill,
 * which a later price change can bring below it), the bill divided equally, or
 * the whole bill when it isn't shared. Not rounded, like
 * [SubscriptionCost]: the display rounds.
 */
fun SubscriptionEntity.myShare(): BigDecimal {
    myShareAmount?.let { return it.min(amount).max(BigDecimal.ZERO) }
    shareSplitCount?.takeIf { it > 1 }?.let { return amount.divide(BigDecimal(it), MathContext.DECIMAL64) }
    return amount
}

/** Whether only part of this bill is yours ([myShare] is less than the bill). */
val SubscriptionEntity.isShared: Boolean
    get() = myShareAmount != null || (shareSplitCount ?: 0) > 1
