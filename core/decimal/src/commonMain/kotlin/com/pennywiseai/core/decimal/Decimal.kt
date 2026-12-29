package com.pennywiseai.core.decimal

/**
 * An arbitrary-precision signed decimal: an unscaled integer and a scale, its value
 * unscaled × 10^-scale. On Android it *is* `java.math.BigDecimal` (a typealias), so every
 * member here is declared exactly as the JDK declares it. On iOS it is an implementation
 * that matches the JDK: scale-sensitive [equals] and [hashCode] (`1.0 != 1.00`), [compareTo]
 * that ignores scale, every [RoundingMode], and [toString] with the JDK's exponent forms
 * (`1E+3`, `1.23E-7`), which is the TEXT Android stores.
 *
 * `BigDecimal.ZERO` and `BigDecimal.valueOf` are Java statics a typealias can't expose,
 * so common code uses [Decimals] and [decimalOf]; the Kotlin operators are in DecimalOperators.kt.
 */
expect class Decimal : Comparable<Decimal> {
    constructor(value: String)
    constructor(value: Int)
    constructor(value: Long)

    fun scale(): Int

    fun precision(): Int

    fun signum(): Int

    fun negate(): Decimal

    fun abs(): Decimal

    fun add(augend: Decimal): Decimal

    fun subtract(subtrahend: Decimal): Decimal

    fun multiply(multiplicand: Decimal): Decimal

    /** The exact quotient; throws [ArithmeticException] if it doesn't terminate (1/3). */
    fun divide(divisor: Decimal): Decimal

    /** The quotient at this value's scale. */
    fun divide(divisor: Decimal, roundingMode: RoundingMode): Decimal

    fun divide(divisor: Decimal, scale: Int, roundingMode: RoundingMode): Decimal

    fun remainder(divisor: Decimal): Decimal

    fun pow(n: Int): Decimal

    /** Throws [ArithmeticException] if the value doesn't fit [newScale] exactly. */
    fun setScale(newScale: Int): Decimal

    fun setScale(newScale: Int, roundingMode: RoundingMode): Decimal

    fun stripTrailingZeros(): Decimal

    fun movePointLeft(n: Int): Decimal

    fun movePointRight(n: Int): Decimal

    fun max(`val`: Decimal): Decimal

    fun min(`val`: Decimal): Decimal

    fun toPlainString(): String

    override fun compareTo(other: Decimal): Int

    fun toDouble(): Double

    fun toFloat(): Float

    fun toLong(): Long

    fun toInt(): Int
}

/** `java.math.RoundingMode`: the same constants, in the same order. */
expect enum class RoundingMode {
    UP,
    DOWN,
    CEILING,
    FLOOR,
    HALF_UP,
    HALF_DOWN,
    HALF_EVEN,
    UNNECESSARY,
}

/** `BigDecimal.valueOf(long)`: scale 0. */
expect fun decimalOf(value: Long): Decimal

/** `BigDecimal.valueOf(long, int)`: [unscaledValue] × 10^-[scale]. */
expect fun decimalOf(unscaledValue: Long, scale: Int): Decimal

/** `unscaledValue().toString()`: common code has no `BigInteger`. */
expect fun Decimal.unscaledValueString(): String

/** Kotlin's `String.toBigDecimalOrNull()`: null for anything `BigDecimal(String)` rejects. Like it, reads any Unicode digit. */
expect fun String.toDecimalOrNull(): Decimal?

/**
 * Kotlin's `Double.toBigDecimal()`, which is `BigDecimal(toString())` on the JVM. The digits are
 * the runtime's: iOS follows JDK 19+ (the shortest that reads back), while an Android version's
 * `Double.toString` may print longer ones for a few values, such as 1e23. Don't compare or store
 * the result across platforms; read amounts from text.
 */
expect fun Double.toDecimal(): Decimal
