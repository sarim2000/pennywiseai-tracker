package com.pennywiseai.shared.domain.rules

/** The account condition compares a whole named bank and a canonical four-digit account suffix. */
internal data class RuleAccountIdentity private constructor(val bank: String, val suffix: String) {
    val key: String get() = "$bank||$suffix"

    fun matches(other: RuleAccountIdentity): Boolean =
        bank.equals(other.bank, ignoreCase = true) && suffix == other.suffix

    companion object {
        private const val MAX_BANK_LENGTH = 200
        private val placeholderBanks = setOf("unknown bank", "unknown", "bank", "upi", "paytm")

        fun from(bankName: String?, accountLast4: String?): RuleAccountIdentity? {
            val bank = bankName?.trim() ?: return null
            val foldedBank = bank.lowercase()
            if (bank.isEmpty() || bank.length > MAX_BANK_LENGTH || foldedBank in placeholderBanks || foldedBank.startsWith("upi (")) return null
            if (bank.any { it == '|' || it.isISOControl() || it.category == CharCategory.LINE_SEPARATOR ||
                    it.category == CharCategory.PARAGRAPH_SEPARATOR || it.category == CharCategory.FORMAT }
            ) return null
            val suffix = accountLast4?.takeIf { it.length == 4 && it.all { digit -> digit in '0'..'9' } } ?: return null
            return RuleAccountIdentity(bank, suffix)
        }

        fun parse(key: String): RuleAccountIdentity? {
            if (key.length > MAX_BANK_LENGTH + 6) return null
            val parts = key.split("||", limit = 3)
            if (parts.size != 2) return null
            return from(parts[0], parts[1])?.takeIf { it.key == key }
        }

        fun ledgerKey(bankName: String?, accountLast4: String?, transactionHash: String? = null): String? {
            // The AI SMS fingerprint marks a path that can infer the bank. A plausible name
            // and four digits alone don't establish an account in these rows.
            if (transactionHash?.startsWith("ai_") == true) return null
            return from(bankName, accountLast4)?.key
        }

        fun supports(operator: String?, value: String): Boolean =
            (operator == "EQUALS" || operator == "NOT_EQUALS") && parse(value) != null
    }
}
