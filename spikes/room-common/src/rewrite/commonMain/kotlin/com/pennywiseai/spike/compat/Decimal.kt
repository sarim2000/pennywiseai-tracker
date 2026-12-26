package com.pennywiseai.spike.compat

/**
 * Stand-in for core/decimal (plan D4, spike S2): only the members the copied database code
 * calls. Android maps it onto java.math.BigDecimal, so Room stores the same TEXT.
 */
expect class Decimal : Comparable<Decimal> {
    constructor(value: String)

    fun add(augend: Decimal): Decimal
    fun subtract(subtrahend: Decimal): Decimal
    fun multiply(multiplicand: Decimal): Decimal
    fun negate(): Decimal
    fun abs(): Decimal
    fun signum(): Int
    fun stripTrailingZeros(): Decimal
    fun toPlainString(): String
    override fun compareTo(other: Decimal): Int
}

/** `BigDecimal.ZERO`: a typealiased actual can't carry Java statics through a companion. */
expect val DecimalZero: Decimal

operator fun Decimal.plus(other: Decimal): Decimal = add(other)

operator fun Decimal.minus(other: Decimal): Decimal = subtract(other)

operator fun Decimal.times(other: Decimal): Decimal = multiply(other)

operator fun Decimal.unaryMinus(): Decimal = negate()
