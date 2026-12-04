package com.pennywiseai.core.decimal

// The Kotlin stdlib's JVM-only BigDecimal operators and conversions, for common code.
// On Android they compile to the same BigDecimal calls the stdlib ones make.

/** `BigDecimal.ZERO`, `ONE` and `TEN`. */
object Decimals {
    val ZERO: Decimal = decimalOf(0L)
    val ONE: Decimal = decimalOf(1L)
    val TEN: Decimal = decimalOf(10L)
}

operator fun Decimal.plus(other: Decimal): Decimal = add(other)

operator fun Decimal.minus(other: Decimal): Decimal = subtract(other)

operator fun Decimal.times(other: Decimal): Decimal = multiply(other)

/** Like the stdlib's: the quotient at this value's scale, rounded [RoundingMode.HALF_EVEN]. */
operator fun Decimal.div(other: Decimal): Decimal = divide(other, RoundingMode.HALF_EVEN)

operator fun Decimal.rem(other: Decimal): Decimal = remainder(other)

operator fun Decimal.unaryMinus(): Decimal = negate()

operator fun Decimal.inc(): Decimal = add(Decimals.ONE)

operator fun Decimal.dec(): Decimal = subtract(Decimals.ONE)

fun String.toDecimal(): Decimal = Decimal(this)

fun Int.toDecimal(): Decimal = decimalOf(toLong())

fun Long.toDecimal(): Decimal = decimalOf(this)
