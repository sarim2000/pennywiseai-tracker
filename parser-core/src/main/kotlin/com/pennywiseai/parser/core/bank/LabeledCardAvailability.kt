package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.ParsedAvailableCredit

private val availabilityValue = Regex(
    """\s*([A-Z]{3})\s+([0-9][0-9,]*(?:\.\d{1,2})?)(?![\d,]|\.\d)""", RegexOption.IGNORE_CASE
)
private val availabilityTrailer = Regex(
    """(?:\.\s*|\s+)(?:$|(?:Not\s+you|If\s+not\s+you|SMS\s+BLOCK|Call\s+on|For\s+more\s+details)\b)""",
    RegexOption.IGNORE_CASE
)
private val standardAmount = Regex("""(?:[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)(?:\.\d{1,2})?""")
private val indianGroupedAmount = Regex("""[0-9]{1,2}(?:,[0-9]{2})+,[0-9]{3}(?:\.\d{1,2})?""")

/** Only called after a bank has matched its verified credit-card purchase template. */
internal fun labeledCardAvailability(
    message: String,
    label: Regex,
    expectedCurrency: String?
): ParsedAvailableCredit? {
    val field = label.findAll(message).take(2).toList().singleOrNull() ?: return null
    val value = availabilityValue.matchAt(message, field.range.last + 1) ?: return null
    val currency = value.groupValues[1].uppercase()
    if (expectedCurrency != null && currency != expectedCurrency) return null
    val afterValue = value.range.last + 1
    if (afterValue != message.length && availabilityTrailer.matchAt(message, afterValue) == null) return null
    return groupedCardAvailability(value.groupValues[2], currency)
}

/** The currency has already been read from an explicit availability field. */
internal fun groupedCardAvailability(raw: String, currency: String): ParsedAvailableCredit? {
    if (!standardAmount.matches(raw) && !(currency == "INR" && indianGroupedAmount.matches(raw))) return null
    return raw.replace(",", "").toBigDecimalOrNull()?.let { ParsedAvailableCredit(it, currency) }
}
