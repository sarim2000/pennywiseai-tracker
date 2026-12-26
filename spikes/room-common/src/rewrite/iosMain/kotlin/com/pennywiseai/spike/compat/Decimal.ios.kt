package com.pennywiseai.spike.compat

/** Compile-only stand-in on Double. NOT the D4 implementation: spike S2 owns that. */
actual class Decimal actual constructor(private val value: String) : Comparable<Decimal> {
    private val number get() = value.toDouble()

    actual fun add(augend: Decimal): Decimal = Decimal((number + augend.number).toString())
    actual fun subtract(subtrahend: Decimal): Decimal = Decimal((number - subtrahend.number).toString())
    actual fun multiply(multiplicand: Decimal): Decimal = Decimal((number * multiplicand.number).toString())
    actual fun negate(): Decimal = Decimal((-number).toString())
    actual fun abs(): Decimal = if (number < 0) negate() else this
    actual fun signum(): Int = number.compareTo(0.0).coerceIn(-1, 1)
    actual fun stripTrailingZeros(): Decimal = this
    actual fun toPlainString(): String = value
    actual override fun compareTo(other: Decimal): Int = number.compareTo(other.number)
    override fun toString(): String = value
}

actual val DecimalZero: Decimal = Decimal("0")
