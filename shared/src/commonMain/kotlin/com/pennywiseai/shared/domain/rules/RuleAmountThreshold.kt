package com.pennywiseai.shared.domain.rules

import com.pennywiseai.shared.domain.money.MinorUnits

/**
 * A decimal written in major units, independent of any currency. Comparing the number of
 * integer positions and the significant digits avoids rounding, overflow and scale expansion.
 */
internal class RuleAmountThreshold private constructor(
    private val sign: Int,
    private val significantDigits: String,
    private val integerPositions: Long
) {
    fun compareTransactionAmount(amountMinor: Long, currency: String): Int {
        val amountSign = amountMinor.compareTo(0)
        if (amountSign != sign) return amountSign.compareTo(sign)
        if (amountSign == 0) return 0

        // Converting the signed value to text also handles Long.MIN_VALUE exactly.
        val digits = amountMinor.toString().removePrefix("-")
        val amountIntegerPositions = (digits.length - MinorUnits.digits(currency)).toLong()
        val positions = amountIntegerPositions.compareTo(integerPositions)
        // After trailing zeros are removed, a longer matching prefix has more magnitude.
        val magnitude = if (positions != 0) positions else digits.trimEnd('0').compareTo(significantDigits)
        return amountSign * magnitude
    }

    companion object {
        fun parse(value: String): RuleAmountThreshold? {
            val exponentAt = value.indexOfFirst { it == 'e' || it == 'E' }
            val significand = if (exponentAt < 0) value else value.substring(0, exponentAt)
            val exponent = if (exponentAt < 0) 0L else signedExponent(value.substring(exponentAt + 1)) ?: return null
            val first = significand.firstOrNull()
            val unsigned = if (first == '+' || first == '-') significand.drop(1) else significand
            val point = unsigned.indexOf('.')
            val fractionalDigits = if (point < 0) 0L else (unsigned.length - point - 1).toLong()
            // BigDecimal requires the resulting scale to fit Int, which is wider than
            // an Int exponent for some valid significands.
            if (exponent !in (fractionalDigits - Int.MAX_VALUE)..(fractionalDigits - Int.MIN_VALUE)) return null
            val scale = fractionalDigits - exponent

            val digits = buildString {
                for ((index, digit) in unsigned.withIndex()) {
                    if (index != point) append(digit.digitToIntOrNull() ?: return null)
                }
            }
            if (digits.isEmpty()) return null
            val nonzero = digits.trimStart('0')
            if (nonzero.isEmpty()) return RuleAmountThreshold(0, "", 0)
            return RuleAmountThreshold(
                if (significand.startsWith('-')) -1 else 1,
                nonzero.trimEnd('0'),
                nonzero.length - scale
            )
        }

        private fun signedExponent(value: String): Long? {
            val first = value.firstOrNull() ?: return null
            return buildString(value.length) {
                for ((index, digit) in value.withIndex()) {
                    if (index == 0 && (first == '+' || first == '-')) append(first)
                    else append(digit.digitToIntOrNull() ?: return null)
                }
            }.toLongOrNull()
        }
    }
}
