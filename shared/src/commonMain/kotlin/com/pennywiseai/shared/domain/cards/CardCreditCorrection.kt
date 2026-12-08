package com.pennywiseai.shared.domain.cards

import com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity
import com.pennywiseai.shared.data.local.entity.SharedCardEntity
import com.pennywiseai.shared.domain.money.MinorUnits
import com.pennywiseai.shared.domain.usecase.BankParseAttempt
import com.pennywiseai.shared.domain.usecase.parseBankSms

/** The exact proposed changes, without keeping the pasted message or writing anything. */
class CardCreditCorrectionReview internal constructor(
    internal val evidence: CardCreditEvidence,
    internal val plan: CardCreditCorrectionPlan
) {
    val credit: ReportedCardCredit get() = plan.credit
    val transactionAmountMinor: Long get() = evidence.transactionAmountMinor
    val transactionCurrency: String get() = evidence.transactionCurrency
    val clearsLegacyBalance: Boolean get() = plan.legacyBalanceMinor != null
    val removesBalanceCheckpoint: Boolean get() = plan.checkpoint != null
    val updatesAvailableCredit: Boolean get() = plan.saveObservation
}

internal data class CardCreditEvidence(
    val transactionHash: String,
    val expectedTransactionId: Long?,
    val transactionAmountMinor: Long,
    val transactionType: String,
    val transactionCurrency: String,
    val credit: ReportedCardCredit,
    val legacyAvailabilityMinor: Long?
)

internal data class CardCreditCorrectionPlan(
    val transactionId: Long,
    val credit: ReportedCardCredit,
    val legacyBalanceMinor: Long?,
    val checkpoint: SharedAccountBalanceEntity?,
    val survivingAccount: SharedAccountBalanceEntity?,
    val managedCard: SharedCardEntity?,
    val saveObservation: Boolean
)

internal fun parseCardCreditEvidence(
    bankName: String,
    cardLast4: String,
    expectedTransactionId: Long?,
    sender: String?,
    body: String,
    now: Long
): CardCreditEvidence? {
    if (body.isBlank() || body.length > 4_000 || now <= 0) return null
    // The sender is optional in the sheet. These parsers do not accept their own bank name.
    val fallbackSender = when (bankName.trim()) {
        "First Abu Dhabi Bank" -> "FAB"
        "Nations Trust Bank" -> "NationsSMS"
        else -> bankName
    }
    val result = parseBankSms(sender?.takeIf { it.isNotBlank() } ?: fallbackSender, body, now)
    val parsed = (result as? BankParseAttempt.Parsed)?.sms ?: return null
    val credit = parsed.reportedCredit(now) ?: return null
    if (!credit.bankName.equals(bankName.trim(), true) || credit.cardLast4 != cardLast4) return null
    val amount = MinorUnits.fromPlain(parsed.amount, parsed.currency)?.takeIf { it > 0 } ?: return null

    // These typed formats formerly put their available-limit number in the balance field.
    // The old parsers left accountCurrency unset, so the legacy figures used the purchase currency.
    val legacy = when (credit.bankName) {
        "Emirates Islamic", "First Abu Dhabi Bank" -> credit.currency == "AED"
        "Nations Trust Bank" -> credit.currency == "LKR" && parsed.currency == "LKR"
        "Standard Chartered Bank" -> credit.currency == "PKR" && parsed.currency == "PKR"
        else -> false
    }
    val legacyAvailabilityMinor = parsed.reportedAvailableCredit?.amount
        ?.takeIf { legacy && parsed.balance == null && parsed.accountCurrency == null }
        ?.let { MinorUnits.fromPlain(it, parsed.currency) }
    return CardCreditEvidence(
        parsed.transactionHash, expectedTransactionId, amount, parsed.type, parsed.currency, credit, legacyAvailabilityMinor
    )
}
