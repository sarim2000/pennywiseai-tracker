package com.pennywiseai.shared.domain.merchants

/** An alias changes presentation without changing the ledger's original merchant or its hash. */
object MerchantAliasNames {
    const val MAX_ALIAS_LENGTH = 80

    fun key(merchant: String): String = merchant.trim().lowercase()

    fun validatedAlias(value: String): String? =
        value.trim().takeIf { it.isNotEmpty() && it.length <= MAX_ALIAS_LENGTH }
}
