package com.pennywiseai.parser.core.bank

internal object FinancialMessageSafety {

    fun hasExplicitFailure(message: String, additionalPhrases: Collection<String> = emptyList()): Boolean {
        val lower = message.lowercase()
        return GENERIC_FAILURES.any { lower.contains(it) } ||
            additionalPhrases.any { lower.contains(it.lowercase()) }
    }

    fun isSecurityCode(message: String): Boolean {
        val lower = message.lowercase()
        return OTP_WORD.containsMatchIn(lower) || SECURITY_PHRASES.any { lower.contains(it) }
    }

    fun isOperationalOrPromotionalNotice(message: String): Boolean {
        val lower = message.lowercase()
        return OPERATIONAL_PHRASES.any { lower.contains(it) }
    }

    // A whole word: "HOTPOT" is a restaurant, not a one-time code.
    private val OTP_WORD = Regex("""(?<![a-z])otps?(?![a-z])""")
    private val GENERIC_FAILURES = listOf(
        "declined", "decline", "failed", "failure", "not successful",
        "was not completed", "could not be completed", "rejected",
        "cancelled", "canceled", "reversed due to error"
    )
    private val SECURITY_PHRASES = listOf(
        "your code is", "verification code", "one time password",
        "one-time password", "الرقم السري"
    )
    private val OPERATIONAL_PHRASES = listOf(
        "scheduled maintenance", "service interruption", "service is unavailable",
        "terms and conditions", "learn more", "exclusive offer", "cashback offer"
    )
}
