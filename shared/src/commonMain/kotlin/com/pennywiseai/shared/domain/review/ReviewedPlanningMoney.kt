package com.pennywiseai.shared.domain.review

import com.pennywiseai.shared.domain.money.MinorUnits

internal object ReviewedPlanningMoney {
    private val wholeCurrencies = setOf("JPY", "KRW", "VND", "CLP", "ISK", "UGX")
    private val supportedCurrencies = setOf(
        "AED", "ARS", "AUD", "BDT", "BHD", "BRL", "BYN", "CAD", "CHF", "CNY", "COP", "CZK", "DKK",
        "EGP", "ETB", "EUR", "GBP", "HKD", "HUF", "IDR", "ILS", "INR", "IRR", "JOD", "KES", "KWD",
        "LKR", "MXN", "MYR", "MZN", "NGN", "NOK", "NPR", "NZD", "OMR", "PHP", "PKR", "PLN", "QAR",
        "RUB", "SAR", "SEK", "SGD", "THB", "TRY", "TWD", "TZS", "USD", "UYU"
    ) + wholeCurrencies + MinorUnits.THREE_DECIMAL_CURRENCIES
    private val plainDecimal = Regex("[0-9]{1,19}(\\.[0-9]{1,12})?")

    fun storedCurrency(raw: String): String = raw.trim().uppercase().also {
        require(it.length == 3 && it.all { c -> c in 'A'..'Z' }) { "Use a three-letter currency code." }
    }

    fun currency(raw: String): String = storedCurrency(raw).also {
        require(it in supportedCurrencies) { "Choose a supported currency code." }
    }

    /** The native entry precision can be narrower than the scale in storage (JPY stores ×100). */
    fun minor(raw: String, currency: String, allowZero: Boolean): Long {
        val value = raw.trim()
        require(plainDecimal.matches(value)) { "Use a plain decimal amount." }
        val digits = MinorUnits.digits(currency)
        val fraction = value.substringAfter('.', "").trimEnd('0')
        val allowedDigits = if (currency.uppercase() in wholeCurrencies) 0 else digits
        require(fraction.length <= allowedDigits) { "The amount has too many decimal places." }
        val stored = value.substringBefore('.') + fraction.padEnd(digits, '0')
        val amount = requireNotNull(stored.toLongOrNull()) { "The amount is too large." }
        require(allowZero || amount > 0) { "The amount must be positive." }
        return amount
    }
}
