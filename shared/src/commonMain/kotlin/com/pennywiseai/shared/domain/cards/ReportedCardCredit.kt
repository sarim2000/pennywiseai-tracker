package com.pennywiseai.shared.domain.cards

/** Available credit stated by a bank at capture time, in the card's own currency. */
data class ReportedCardCredit(
    val bankName: String,
    val cardLast4: String,
    val currency: String,
    val availableMinor: Long,
    val reportedAtEpochMillis: Long
)
