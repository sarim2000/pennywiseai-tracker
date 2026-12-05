package com.pennywiseai.shared.domain.merchants

internal object MerchantClassifier {
    // Match Android's learned-category lookup and SQLite NOCASE. Do not merge Unicode variants
    // such as CAFÉ and Café or use the display-name alias as a payee identity.
    fun key(merchant: String): String = merchant.trim().map { if (it in 'A'..'Z') it + 32 else it }.joinToString("")

    fun isPlaceholder(merchant: String): Boolean {
        val name = merchant.trim().lowercase()
        return name.isEmpty() || name in unknownNames || atm.containsMatchIn(name) || channel.matches(name)
    }

    fun transactionTypes(isIncome: Boolean): List<String> = if (isIncome) incomeTypes else spendTypes

    fun canApply(merchant: String, categoryIsIncome: Boolean?, transactionType: String): Boolean =
        categoryIsIncome != null && transactionType in transactionTypes(categoryIsIncome) && !isPlaceholder(merchant)

    private val incomeTypes = listOf("INCOME")
    private val spendTypes = listOf("EXPENSE", "CREDIT")
    private val unknownNames = setOf("unknown merchant", "transfer", "transaction alert")
    private val atm = Regex("""\batm\b""")
    private val channel = Regex(
        """(upi|neft|imps|rtgs|ibft|raast|tips|npsb|visa|pos|fund|bank|account|cash|wallet|mobile money|mobile banking)""" +
            """( (transfer|credit|debit|transaction|payment|withdrawal|deposit|load))?|transfer via .*"""
    )
}
