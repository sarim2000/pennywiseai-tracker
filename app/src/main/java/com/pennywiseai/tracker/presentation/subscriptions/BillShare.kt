package com.pennywiseai.tracker.presentation.subscriptions

import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import java.math.BigDecimal
import java.math.MathContext

/** How a bill is shared with other people, as picked in the edit sheet. */
enum class BillShareMode { NONE, FIXED, EQUAL }

/** Why the share typed into the edit sheet can't be saved. */
enum class BillShareError { AMOUNT_INVALID, AMOUNT_TOO_HIGH, TOO_FEW_PEOPLE }

/**
 * The share fields as typed into the edit sheet: your fixed part of the bill,
 * or the number of people it's split equally between, you included.
 */
data class BillShareInput(
    val mode: BillShareMode,
    val amountText: String = "",
    val peopleText: String = "",
) {
    private val amount: BigDecimal? get() = amountText.trim().toBigDecimalOrNull()
    private val people: Int? get() = peopleText.trim().toIntOrNull()

    /** What's wrong with the input against a bill of [billAmount] (null while that's unreadable), or null. */
    fun error(billAmount: BigDecimal?): BillShareError? = when (mode) {
        BillShareMode.NONE -> null
        BillShareMode.FIXED -> {
            val share = amount
            when {
                share == null || share.signum() < 0 -> BillShareError.AMOUNT_INVALID
                billAmount != null && share > billAmount -> BillShareError.AMOUNT_TOO_HIGH
                else -> null
            }
        }
        BillShareMode.EQUAL -> if ((people ?: 0) < MIN_PEOPLE) BillShareError.TOO_FEW_PEOPLE else null
    }

    /** Each person's part of [billAmount] when split equally, or null when the input isn't a valid split. */
    fun equalShare(billAmount: BigDecimal?): BigDecimal? {
        if (mode != BillShareMode.EQUAL || billAmount == null || error(billAmount) != null) return null
        return billAmount.divide(BigDecimal(requireNotNull(people)), MathContext.DECIMAL64)
    }

    /** The two columns to store for a valid input: [SubscriptionEntity.myShareAmount] and [SubscriptionEntity.shareSplitCount]. */
    fun toColumns(): Pair<BigDecimal?, Int?> = when (mode) {
        BillShareMode.NONE -> null to null
        BillShareMode.FIXED -> amount to null
        BillShareMode.EQUAL -> null to people
    }

    companion object {
        const val MIN_PEOPLE = 2

        /** The input that shows [subscription]'s stored share. */
        fun of(subscription: SubscriptionEntity): BillShareInput = when {
            subscription.myShareAmount != null ->
                BillShareInput(BillShareMode.FIXED, amountText = subscription.myShareAmount.stripTrailingZeros().toPlainString())
            (subscription.shareSplitCount ?: 0) >= MIN_PEOPLE ->
                BillShareInput(BillShareMode.EQUAL, peopleText = subscription.shareSplitCount.toString())
            else -> BillShareInput(BillShareMode.NONE)
        }
    }
}
