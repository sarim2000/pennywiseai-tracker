package com.pennywiseai.core.decimal

/**
 * `java.math.BigDecimal` for Kotlin/Native: [unscaled] × 10^-[scale], with the JDK's
 * results, scales and string forms for every member. Where the JDK's algorithm isn't
 * obvious from its result, the member says which rule it follows. The golden tables in
 * commonTest, written by the real JDK, pin all of it.
 */
actual class Decimal private constructor(
    private val unscaled: BigInt,
    private val scale: Int,
) : Comparable<Decimal> {

    private var digitCount = 0

    private constructor(parsed: Parsed) : this(parsed.unscaled, parsed.scale)

    actual constructor(value: String) : this(parse(value))

    actual constructor(value: Int) : this(BigInt.of(value.toLong()), 0)

    actual constructor(value: Long) : this(BigInt.of(value), 0)

    actual fun scale(): Int = scale

    actual fun precision(): Int {
        if (digitCount == 0) digitCount = unscaled.magnitudeString().length
        return digitCount
    }

    actual fun signum(): Int = unscaled.signum

    actual fun negate(): Decimal = Decimal(unscaled.negate(), scale)

    actual fun abs(): Decimal = if (signum() < 0) negate() else this

    /** The operand with the smaller scale is raised to the other's; only a nonzero one can overflow (JDK checkScale). */
    actual fun add(augend: Decimal): Decimal {
        val diff = scale.toLong() - augend.scale
        return when {
            diff == 0L -> Decimal(unscaled + augend.unscaled, scale)
            diff > 0 -> Decimal(unscaled + augend.unscaled.timesPow10(checkScale(augend.unscaled, diff)), scale)
            else -> Decimal(unscaled.timesPow10(checkScale(unscaled, -diff)) + augend.unscaled, augend.scale)
        }
    }

    actual fun subtract(subtrahend: Decimal): Decimal = add(subtrahend.negate())

    /** The JDK checks the product's scale against this value, not the product: 1E-2147483647 × 0.0 throws. */
    actual fun multiply(multiplicand: Decimal): Decimal {
        val productScale = checkScale(unscaled, scale.toLong() + multiplicand.scale)
        return Decimal(unscaled * multiplicand.unscaled, productScale)
    }

    /**
     * The JDK returns the exact quotient at the scale closest to this.scale - divisor.scale
     * that holds it. With the fraction n/d in lowest terms and d = 2^a·5^b, that is the
     * preferred scale + max(a, b); any other prime in d means it doesn't terminate.
     * The JDK gets there by dividing to enough digits and stripping zeros, so it also
     * throws when the preferred scale or that longer quotient's doesn't fit (1E-2147483647 / 1).
     */
    actual fun divide(divisor: Decimal): Decimal {
        checkDivisor(divisor)
        val preferred = scale.toLong() - divisor.scale
        if (signum() == 0) return Decimal(BigInt.ZERO, saturate(preferred))
        checkScale(unscaled, preferred)
        val digits = precision() + kotlin.math.ceil(10.0 * divisor.precision() / 3.0).toLong()
        val larger = Decimal(unscaled, precision()).compareMagnitude(Decimal(divisor.unscaled, divisor.precision())) > 0
        checkScale(unscaled, preferred + divisor.precision() - (if (larger) 1 else 0) - precision() + digits)
        var d = divisor.unscaled.abs()
        val g = gcd(unscaled.abs(), d)
        d = d.divRem(g).first
        var twos = 0
        var fives = 0
        while (true) {
            val (q, r) = d.divRem(TWO)
            if (!r.isZero) break
            d = q
            twos++
        }
        while (true) {
            val (q, r) = d.divRem(FIVE)
            if (!r.isZero) break
            d = q
            fives++
        }
        if (d != BigInt.ONE) throw ArithmeticException("Non-terminating decimal expansion; no exact representable decimal result.")
        val raise = maxOf(twos, fives)
        val quotient = unscaled.timesPow10(raise).divRem(divisor.unscaled).first
        return Decimal(quotient, checkScale(unscaled, preferred + raise))
    }

    actual fun divide(divisor: Decimal, roundingMode: RoundingMode): Decimal = divide(divisor, scale, roundingMode)

    /**
     * this / divisor at `scale` = (u1 × 10^(scale + s2 - s1)) / u2, rounded, with the JDK's
     * steps: the dividend is raised to scale + s2, or else the divisor to s1 - scale, each
     * through checkScale on the operand raised. Like the JDK, the raise itself is an Int
     * difference, and one that wraps leaves the operand as it is.
     */
    actual fun divide(divisor: Decimal, scale: Int, roundingMode: RoundingMode): Decimal {
        checkDivisor(divisor)
        var num = unscaled
        var den = divisor.unscaled
        if (checkScale(unscaled, scale.toLong() + divisor.scale) > this.scale) {
            val raise = scale + divisor.scale - this.scale
            if (raise > 0) num = num.timesPow10(raise)
        } else {
            val raise = checkScale(den, this.scale.toLong() - scale) - divisor.scale
            if (raise > 0) den = den.timesPow10(raise)
        }
        return Decimal(roundedDivide(num, den, roundingMode), scale)
    }

    /**
     * this - q × divisor, where q is the JDK's `divideToIntegralValue`: the truncated
     * quotient at the scale closest to this.scale - divisor.scale that holds it exactly.
     */
    actual fun remainder(divisor: Decimal): Decimal {
        checkDivisor(divisor)
        val preferred = saturate(scale.toLong() - divisor.scale)
        val q = if (compareMagnitude(divisor) < 0) {
            Decimal(BigInt.ZERO, preferred)
        } else {
            val whole = divide(divisor, 0, RoundingMode.DOWN).unscaled
            if (preferred >= 0) {
                Decimal(whole.timesPow10(preferred), preferred)
            } else {
                val (stripped, zeros) = whole.stripTens(-preferred.toLong())
                Decimal(stripped, -zeros.toInt())
            }
        }
        return subtract(q.multiply(divisor))
    }

    actual fun pow(n: Int): Decimal {
        if (n < 0 || n > 999_999_999) throw ArithmeticException("Invalid operation")
        // Like the JDK, check the scale before computing a power that can't be kept.
        val newScale = checkScale(unscaled, scale.toLong() * n)
        return Decimal(unscaled.pow(n), newScale)
    }

    actual fun setScale(newScale: Int): Decimal = setScale(newScale, RoundingMode.UNNECESSARY)

    actual fun setScale(newScale: Int, roundingMode: RoundingMode): Decimal {
        if (newScale == scale) return this
        if (signum() == 0) return Decimal(BigInt.ZERO, newScale)
        return if (newScale > scale) {
            Decimal(unscaled.timesPow10(checkScale(unscaled, newScale.toLong() - scale)), newScale)
        } else {
            val drop = checkScale(unscaled, scale.toLong() - newScale)
            Decimal(roundedDivide(unscaled, BigInt.pow10(drop), roundingMode), newScale)
        }
    }

    actual fun stripTrailingZeros(): Decimal {
        if (signum() == 0) return Decimals.ZERO
        val (stripped, zeros) = unscaled.stripTens(Long.MAX_VALUE)
        return if (zeros == 0L) this else Decimal(stripped, checkScale(stripped, scale.toLong() - zeros))
    }

    actual fun movePointLeft(n: Int): Decimal = movePoint(n.toLong())

    actual fun movePointRight(n: Int): Decimal = movePoint(-n.toLong())

    actual fun max(`val`: Decimal): Decimal = if (compareTo(`val`) >= 0) this else `val`

    actual fun min(`val`: Decimal): Decimal = if (compareTo(`val`) <= 0) this else `val`

    actual fun toPlainString(): String {
        if (scale == 0) return unscaled.toString()
        if (scale < 0) {
            if (signum() == 0) return "0"
            // The JDK's limits: a zero count beyond Int, or a string longer than Int, throws.
            if (scale == Int.MIN_VALUE) throw ArithmeticException("Overflow")
            val zeros = -scale
            val text = unscaled.toString()
            if (text.length + zeros < 0) throw OutOfMemoryError("too large to fit in a String")
            return text + "0".repeat(zeros)
        }
        val digits = unscaled.magnitudeString()
        val sign = if (signum() < 0) "-" else ""
        val point = digits.length - scale
        return when {
            point > 0 -> sign + digits.substring(0, point) + "." + digits.substring(point)
            else -> {
                if (sign.length + 2 + scale < 0) throw OutOfMemoryError("too large to fit in a String")
                sign + "0." + "0".repeat(-point) + digits
            }
        }
    }

    /** The JDK's scientific form: plain unless the scale is negative or the adjusted exponent is below -6. */
    override fun toString(): String {
        if (scale == 0) return unscaled.toString()
        val coefficient = unscaled.magnitudeString()
        val adjusted = -scale.toLong() + (coefficient.length - 1)
        return buildString {
            if (signum() < 0) append('-')
            if (scale >= 0 && adjusted >= -6) {
                val pad = scale - coefficient.length
                if (pad >= 0) {
                    append("0.")
                    repeat(pad) { append('0') }
                    append(coefficient)
                } else {
                    append(coefficient, 0, -pad)
                    append('.')
                    append(coefficient, -pad, coefficient.length)
                }
            } else {
                append(coefficient[0])
                if (coefficient.length > 1) {
                    append('.')
                    append(coefficient, 1, coefficient.length)
                }
                if (adjusted != 0L) {
                    append('E')
                    if (adjusted > 0) append('+')
                    append(adjusted)
                }
            }
        }
    }

    actual override fun compareTo(other: Decimal): Int {
        if (scale == other.scale) return unscaled.compareTo(other.unscaled)
        val sign = signum()
        if (sign != other.signum()) return sign.compareTo(other.signum())
        if (sign == 0) return 0
        val cmp = compareMagnitude(other)
        return if (sign > 0) cmp else -cmp
    }

    override fun equals(other: Any?): Boolean =
        other is Decimal && scale == other.scale && unscaled == other.unscaled

    override fun hashCode(): Int = 31 * unscaled.jvmHashCode() + scale

    actual fun toDouble(): Double = scientific().toDouble()

    actual fun toFloat(): Float = scientific().toFloat()

    /** Like the JDK, no power of ten is built when the integer part is zero (precision <= scale) or 2^64 divides it. */
    actual fun toLong(): Long = when {
        signum() == 0 || scale <= -64 -> 0L
        scale <= 0 -> unscaled.timesPow10(-scale).low64()
        precision() <= scale -> 0L
        else -> unscaled.divRem(BigInt.pow10(scale)).first.low64()
    }

    actual fun toInt(): Int = toLong().toInt()

    internal val unscaledValue: BigInt get() = unscaled

    private fun scientific(): String = "${unscaled}E${-scale.toLong()}"

    private fun compareMagnitude(other: Decimal): Int {
        val a = unscaled.abs()
        val b = other.unscaled.abs()
        if (a.isZero || b.isZero) return a.compareTo(b)
        val adjusted = precision().toLong() - scale
        val otherAdjusted = other.precision().toLong() - other.scale
        if (adjusted != otherAdjusted) return adjusted.compareTo(otherAdjusted)
        return when {
            scale == other.scale -> a.compareTo(b)
            scale < other.scale -> a.timesPow10(other.scale - scale).compareTo(b)
            else -> a.compareTo(b.timesPow10(scale - other.scale))
        }
    }

    /** Unlike the JDK's other no-op cases, n = 0 still clears a negative scale (JDK 21). */
    private fun movePoint(n: Long): Decimal {
        val moved = Decimal(unscaled, checkScale(unscaled, scale.toLong() + n))
        return if (moved.scale < 0) moved.setScale(0, RoundingMode.UNNECESSARY) else moved
    }

    private fun checkDivisor(divisor: Decimal) {
        if (divisor.signum() == 0) {
            throw ArithmeticException(if (signum() == 0) "Division undefined" else "Division by zero")
        }
    }

    private class Parsed(val unscaled: BigInt, val scale: Int)

    internal companion object {
        private val TWO = BigInt.of(2L)
        private val FIVE = BigInt.of(5L)

        fun of(unscaled: BigInt, scale: Int): Decimal = Decimal(unscaled, scale)

        private fun saturate(value: Long): Int = value.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()

        /** The JDK's checkScale: a zero value saturates, anything else throws. */
        private fun checkScale(value: BigInt, scale: Long): Int {
            if (scale in Int.MIN_VALUE..Int.MAX_VALUE) return scale.toInt()
            if (value.isZero) return saturate(scale)
            throw ArithmeticException(if (scale > 0) "Underflow" else "Overflow")
        }

        private fun gcd(a: BigInt, b: BigInt): BigInt {
            var x = a
            var y = b
            while (!y.isZero) {
                val r = x.divRem(y).second
                x = y
                y = r
            }
            return x
        }

        /** num / den rounded by [mode], from the truncated quotient and remainder. */
        private fun roundedDivide(num: BigInt, den: BigInt, mode: RoundingMode): BigInt {
            val (q, r) = num.divRem(den)
            if (r.isZero) return q
            val sign = num.signum * den.signum
            val half = (r.abs() + r.abs()).compareTo(den.abs())
            val awayFromZero = when (mode) {
                RoundingMode.UP -> true
                RoundingMode.DOWN -> false
                RoundingMode.CEILING -> sign > 0
                RoundingMode.FLOOR -> sign < 0
                RoundingMode.HALF_UP -> half >= 0
                RoundingMode.HALF_DOWN -> half > 0
                RoundingMode.HALF_EVEN -> half > 0 || (half == 0 && q.isOdd)
                RoundingMode.UNNECESSARY -> throw ArithmeticException("Rounding necessary")
            }
            return if (awayFromZero) q + BigInt.of(sign.toLong()) else q
        }

        /** `BigDecimal(String)`: sign, digits with at most one point, an optional exponent; any Unicode digit. */
        private fun parse(text: String): Parsed {
            val length = text.length
            if (length == 0) throw NumberFormatException("Empty string")
            var i = 0
            var negative = false
            when (text[0]) {
                '-' -> {
                    negative = true
                    i++
                }
                '+' -> i++
            }
            val digits = CharArray(length)
            var count = 0
            var fraction = 0
            var point = false
            var exponent = 0L
            while (i < length) {
                val c = text[i]
                when {
                    c == '.' -> {
                        if (point) throw NumberFormatException("Character array contains more than one decimal point.")
                        point = true
                    }
                    c == 'e' || c == 'E' -> {
                        exponent = parseExponent(text, i + 1)
                        break
                    }
                    else -> {
                        val digit = if (c in '0'..'9') c - '0' else c.digitToIntOrNull() ?: throw NumberFormatException("Character $c is neither a decimal digit number, decimal point, nor \"e\" notation exponential mark.")
                        digits[count++] = '0' + digit
                        if (point) fraction++
                    }
                }
                i++
            }
            if (count == 0) throw NumberFormatException("No digits found.")
            val scale = fraction - exponent
            if (scale !in Int.MIN_VALUE..Int.MAX_VALUE) throw NumberFormatException("Scale out of range.")
            var first = 0
            while (first < count - 1 && digits[first] == '0') first++
            val unscaled = if (digits[first] == '0') BigInt.ZERO else BigInt.parseDigits(digits, first, count, negative)
            return Parsed(unscaled, scale.toInt())
        }

        private fun parseExponent(text: String, start: Int): Long {
            var i = start
            if (i >= text.length) throw NumberFormatException("No exponent digits.")
            val negative = text[i] == '-'
            if (negative || text[i] == '+') i++
            if (i >= text.length) throw NumberFormatException("No exponent digits.")
            while (text.length - i > 10 && text[i].digitToIntOrNull() == 0) i++
            if (text.length - i > 10) throw NumberFormatException("Too many nonzero exponent digits.")
            var exponent = 0L
            while (i < text.length) {
                val digit = text[i].digitToIntOrNull() ?: throw NumberFormatException("Not a digit.")
                exponent = exponent * 10 + digit
                i++
            }
            return if (negative) -exponent else exponent
        }
    }
}

actual enum class RoundingMode {
    UP,
    DOWN,
    CEILING,
    FLOOR,
    HALF_UP,
    HALF_DOWN,
    HALF_EVEN,
    UNNECESSARY,
}

private val SMALL = Array(11) { Decimal(it) }

actual fun decimalOf(value: Long): Decimal = if (value in 0L..10L) SMALL[value.toInt()] else Decimal(value)

actual fun decimalOf(unscaledValue: Long, scale: Int): Decimal = Decimal.of(BigInt.of(unscaledValue), scale)

actual fun Decimal.unscaledValueString(): String = unscaledValue.toString()

actual fun String.toDecimalOrNull(): Decimal? {
    return try {
        Decimal(this)
    } catch (e: NumberFormatException) {
        null
    }
}

/**
 * `BigDecimal(toString())` with the JDK's `Double.toString` (JDK 19+): the shortest decimal
 * that reads back as this double, the closest of those to its exact value (ties to an even
 * digit), and at least two digits considered when one would do. Kotlin/Native's own
 * `toString()` isn't always the shortest, so it isn't used.
 */
actual fun Double.toDecimal(): Decimal {
    if (!isFinite()) throw NumberFormatException("Character ${toString()[0]} is neither a decimal digit number, decimal point, nor \"e\" notation exponential mark.")
    if (this == 0.0) return Decimal(if (1.0 / this < 0) "-0.0" else "0.0")
    val exact = exactDecimal(this)
    var chosen: Decimal? = null
    for (digits in 1..17) {
        chosen = closestReadingBack(exact, digits, this)
        if (chosen != null) {
            if (digits == 1) closestReadingBack(exact, 2, this)?.let { two -> chosen = two.stripTrailingZeros() }
            break
        }
    }
    val shortest = (chosen ?: exact).stripTrailingZeros()
    val magnitude = kotlin.math.abs(this)
    val text = if (magnitude >= 1e-3 && magnitude < 1e7) {
        shortest.toPlainString().let { if ('.' in it) it else "$it.0" }
    } else {
        val digits = shortest.unscaledValueString().removePrefix("-")
        val exponent = shortest.precision() - 1L - shortest.scale()
        (if (this < 0) "-" else "") + digits[0] + "." + digits.drop(1).ifEmpty { "0" } + "E" + exponent
    }
    return Decimal(text)
}

/** The exact binary value of [value]: m × 2^e as a decimal. */
private fun exactDecimal(value: Double): Decimal {
    val bits = value.toRawBits()
    val exponentField = ((bits ushr 52) and 0x7FF).toInt()
    val fraction = bits and 0xFFFFFFFFFFFFFL
    val mantissa = if (exponentField == 0) fraction else fraction or (1L shl 52)
    val exponent = if (exponentField == 0) -1074 else exponentField - 1075
    val signed = BigInt.of(if (bits < 0) -mantissa else mantissa)
    return if (exponent >= 0) {
        Decimal.of(signed * BigInt.of(2L).pow(exponent), 0)
    } else {
        Decimal.of(signed * BigInt.of(5L).pow(-exponent), -exponent)
    }
}

/**
 * Of the [digits]-digit decimals that read back as [target], the one closest to [exact]:
 * the nearest one, or a neighbour one unit away where the interval that rounds to
 * [target] is lopsided (at a power of two). Null if none reads back.
 */
private fun closestReadingBack(exact: Decimal, digits: Int, target: Double): Decimal? {
    val drop = exact.precision() - digits
    val nearest = if (drop <= 0) exact else exact.setScale(exact.scale() - drop, RoundingMode.HALF_EVEN)
    if (nearest.toDouble() == target) return nearest
    if (drop <= 0) return null
    val unit = decimalOf(1L, nearest.scale())
    return listOf(nearest.subtract(unit), nearest.add(unit))
        .filter { it.toDouble() == target }
        .minByOrNull { it.subtract(exact).abs() }
}
