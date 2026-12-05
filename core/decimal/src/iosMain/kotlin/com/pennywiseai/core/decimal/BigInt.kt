package com.pennywiseai.core.decimal

/**
 * The unscaled value of the iOS [Decimal]: an immutable signed integer of any size. The
 * magnitude is little-endian unsigned 32-bit words with no zero word on top (zero is empty),
 * the layout `java.math.BigInteger` hashes, so [jvmHashCode] can match it.
 */
internal class BigInt private constructor(
    val signum: Int,
    private val mag: IntArray,
) : Comparable<BigInt> {

    val isZero: Boolean get() = signum == 0

    val isOdd: Boolean get() = signum != 0 && (mag[0] and 1) != 0

    fun negate(): BigInt = if (signum == 0) this else BigInt(-signum, mag)

    fun abs(): BigInt = if (signum < 0) negate() else this

    operator fun plus(other: BigInt): BigInt {
        if (other.signum == 0) return this
        if (signum == 0) return other
        if (signum == other.signum) return BigInt(signum, addMag(mag, other.mag))
        val cmp = compareMag(mag, other.mag)
        return when {
            cmp == 0 -> ZERO
            cmp > 0 -> BigInt(signum, subMag(mag, other.mag))
            else -> BigInt(other.signum, subMag(other.mag, mag))
        }
    }

    operator fun minus(other: BigInt): BigInt = plus(other.negate())

    operator fun times(other: BigInt): BigInt =
        if (signum == 0 || other.signum == 0) ZERO else BigInt(signum * other.signum, mulMag(mag, other.mag))

    /** Truncating division: the quotient rounds toward zero, the remainder takes this value's sign. */
    fun divRem(divisor: BigInt): Pair<BigInt, BigInt> {
        if (divisor.signum == 0) throw ArithmeticException("BigInteger divide by zero")
        if (signum == 0) return ZERO to ZERO
        val (q, r) = divRemMag(mag, divisor.mag)
        return of(signum * divisor.signum, q) to of(signum, r)
    }

    fun pow(n: Int): BigInt {
        var result = ONE
        var base = this
        var e = n
        while (e > 0) {
            if (e and 1 == 1) result *= base
            e = e shr 1
            if (e > 0) base *= base
        }
        return result
    }

    fun timesPow10(n: Int): BigInt = if (n == 0 || signum == 0) this else this * pow10(n)

    /** The largest k with 10^k dividing this value, and this value ÷ 10^k (0 for zero). */
    fun stripTens(limit: Long): Pair<BigInt, Long> {
        if (signum == 0) return this to 0L
        var value = mag
        var count = 0L
        while (count < limit) {
            val (q, r) = divSmall(value, 10)
            if (r != 0) break
            value = q
            count++
        }
        return BigInt(signum, value) to count
    }

    override fun compareTo(other: BigInt): Int = when {
        signum != other.signum -> signum.compareTo(other.signum)
        signum >= 0 -> compareMag(mag, other.mag)
        else -> compareMag(other.mag, mag)
    }

    /** The low 64 bits in two's complement, like `BigInteger.longValue()`. */
    fun low64(): Long {
        val low = if (mag.isEmpty()) 0uL else mag[0].toUInt().toULong()
        val high = if (mag.size < 2) 0uL else mag[1].toUInt().toULong()
        val bits = ((high shl 32) or low).toLong()
        return if (signum < 0) -bits else bits
    }

    /** `java.math.BigInteger.hashCode()`. */
    fun jvmHashCode(): Int {
        var h = 0
        for (i in mag.indices.reversed()) h = 31 * h + mag[i]
        return h * signum
    }

    /** The decimal digits of the magnitude ("0" for zero). */
    fun magnitudeString(): String {
        if (signum == 0) return "0"
        if (mag.size == 1) return mag[0].toUInt().toString()
        if (mag.size == 2) return ((mag[1].w() shl 32) or mag[0].w()).toString()
        val chunks = ArrayList<Int>()
        var value = mag
        while (value.isNotEmpty()) {
            val (q, r) = divSmall(value, CHUNK)
            chunks += r
            value = q
        }
        return buildString {
            append(chunks.last())
            for (i in chunks.size - 2 downTo 0) append(chunks[i].toString().padStart(CHUNK_DIGITS, '0'))
        }
    }

    override fun toString(): String = if (signum < 0) "-" + magnitudeString() else magnitudeString()

    override fun equals(other: Any?): Boolean =
        other is BigInt && signum == other.signum && mag.contentEquals(other.mag)

    override fun hashCode(): Int = jvmHashCode()

    companion object {
        val ZERO = BigInt(0, IntArray(0))
        val ONE = of(1L)

        private const val CHUNK = 1_000_000_000
        private const val CHUNK_DIGITS = 9
        private const val MASK = 0xFFFFFFFFuL

        private val POWERS_OF_TEN: Array<BigInt> = Array(40) { n ->
            var p = ONE
            repeat(n) { p *= of(10L) }
            p
        }

        /** 10^[n]: from the table when small, else by repeated squaring (no recursion, so any [n] is safe). */
        fun pow10(n: Int): BigInt {
            require(n >= 0)
            if (n < POWERS_OF_TEN.size) return POWERS_OF_TEN[n]
            return POWERS_OF_TEN[10].pow(n / 10) * POWERS_OF_TEN[n % 10]
        }

        fun of(value: Long): BigInt {
            if (value == 0L) return ZERO
            val magnitude = if (value < 0) (0L - value).toULong() else value.toULong()
            val low = magnitude.toInt()
            val high = (magnitude shr 32).toInt()
            return BigInt(if (value < 0) -1 else 1, if (high == 0) intArrayOf(low) else intArrayOf(low, high))
        }

        /** [digits] are ASCII decimal digits, at least one. */
        fun parseDigits(digits: CharArray, start: Int, end: Int, negative: Boolean): BigInt {
            var mag = IntArray(0)
            var i = start
            var first = (end - start) % CHUNK_DIGITS
            if (first == 0) first = CHUNK_DIGITS
            while (i < end) {
                val stop = i + if (i == start) first else CHUNK_DIGITS
                var chunk = 0
                while (i < stop) chunk = chunk * 10 + (digits[i++] - '0')
                mag = mulAddSmall(mag, CHUNK, chunk)
            }
            return of(if (negative) -1 else 1, trim(mag))
        }

        private fun of(signum: Int, mag: IntArray): BigInt = if (mag.isEmpty()) ZERO else BigInt(signum, mag)

        private fun Int.w(): ULong = toUInt().toULong()

        private fun trim(a: IntArray): IntArray {
            var n = a.size
            while (n > 0 && a[n - 1] == 0) n--
            return if (n == a.size) a else a.copyOf(n)
        }

        private fun compareMag(a: IntArray, b: IntArray): Int {
            if (a.size != b.size) return a.size.compareTo(b.size)
            for (i in a.indices.reversed()) {
                if (a[i] != b[i]) return a[i].toUInt().compareTo(b[i].toUInt())
            }
            return 0
        }

        private fun addMag(a: IntArray, b: IntArray): IntArray {
            val (long, short) = if (a.size >= b.size) a to b else b to a
            val r = IntArray(long.size + 1)
            var carry = 0uL
            for (i in long.indices) {
                val sum = long[i].w() + (if (i < short.size) short[i].w() else 0uL) + carry
                r[i] = sum.toInt()
                carry = sum shr 32
            }
            r[long.size] = carry.toInt()
            return trim(r)
        }

        /** a - b, for a >= b. */
        private fun subMag(a: IntArray, b: IntArray): IntArray {
            val r = IntArray(a.size)
            var borrow = 0L
            for (i in a.indices) {
                val diff = a[i].w().toLong() - (if (i < b.size) b[i].w().toLong() else 0L) - borrow
                r[i] = diff.toInt()
                borrow = if (diff < 0) 1L else 0L
            }
            return trim(r)
        }

        private fun mulMag(a: IntArray, b: IntArray): IntArray {
            val r = IntArray(a.size + b.size)
            for (i in a.indices) {
                var carry = 0uL
                val ai = a[i].w()
                for (j in b.indices) {
                    val t = ai * b[j].w() + r[i + j].w() + carry
                    r[i + j] = t.toInt()
                    carry = t shr 32
                }
                r[i + b.size] = carry.toInt()
            }
            return trim(r)
        }

        /** a × [factor] + [addend], for factor and addend below 2^31. */
        private fun mulAddSmall(a: IntArray, factor: Int, addend: Int): IntArray {
            val r = IntArray(a.size + 1)
            var carry = addend.toULong()
            for (i in a.indices) {
                val t = a[i].w() * factor.toULong() + carry
                r[i] = t.toInt()
                carry = t shr 32
            }
            r[a.size] = carry.toInt()
            return trim(r)
        }

        /** a ÷ [divisor] and the remainder, for 0 < divisor < 2^31. */
        private fun divSmall(a: IntArray, divisor: Int): Pair<IntArray, Int> {
            val d = divisor.toULong()
            val q = IntArray(a.size)
            var r = 0uL
            for (i in a.indices.reversed()) {
                val cur = (r shl 32) or a[i].w()
                q[i] = (cur / d).toInt()
                r = cur % d
            }
            return trim(q) to r.toInt()
        }

        /** Knuth's algorithm D (Hacker's Delight `divmnu`): a ÷ b and the remainder. */
        private fun divRemMag(a: IntArray, b: IntArray): Pair<IntArray, IntArray> {
            if (compareMag(a, b) < 0) return IntArray(0) to a
            if (b.size == 1) {
                val d = b[0].w()
                val q = IntArray(a.size)
                var r = 0uL
                for (i in a.indices.reversed()) {
                    val cur = (r shl 32) or a[i].w()
                    q[i] = (cur / d).toInt()
                    r = cur % d
                }
                return trim(q) to trim(intArrayOf(r.toInt()))
            }
            val n = b.size
            val m = a.size - n
            val s = b[n - 1].countLeadingZeroBits()
            val vn = shiftLeft(b, s, n)
            val un = shiftLeft(a, s, a.size + 1)
            val q = IntArray(m + 1)
            val base = 1uL shl 32
            val vTop = vn[n - 1].w()
            val vNext = vn[n - 2].w()
            for (j in m downTo 0) {
                val num = (un[j + n].w() shl 32) or un[j + n - 1].w()
                var qhat = num / vTop
                var rhat = num % vTop
                while (qhat >= base || qhat * vNext > ((rhat shl 32) or un[j + n - 2].w())) {
                    qhat--
                    rhat += vTop
                    if (rhat >= base) break
                }
                var k = 0L
                for (i in 0 until n) {
                    val p = qhat * vn[i].w()
                    val t = un[i + j].w().toLong() - k - (p and MASK).toLong()
                    un[i + j] = t.toInt()
                    k = (p shr 32).toLong() - (t shr 32)
                }
                val t = un[j + n].w().toLong() - k
                un[j + n] = t.toInt()
                if (t < 0) {
                    qhat--
                    var carry = 0uL
                    for (i in 0 until n) {
                        val sum = un[i + j].w() + vn[i].w() + carry
                        un[i + j] = sum.toInt()
                        carry = sum shr 32
                    }
                    un[j + n] = (un[j + n].w() + carry).toInt()
                }
                q[j] = qhat.toInt()
            }
            val r = IntArray(n) { i ->
                if (s == 0) un[i] else (un[i] ushr s) or (un[i + 1] shl (32 - s))
            }
            return trim(q) to trim(r)
        }

        private fun shiftLeft(a: IntArray, s: Int, size: Int): IntArray {
            val r = IntArray(size)
            if (s == 0) {
                a.copyInto(r)
                return r
            }
            var carry = 0
            for (i in a.indices) {
                r[i] = (a[i] shl s) or carry
                carry = a[i] ushr (32 - s)
            }
            if (a.size < size) r[a.size] = carry
            return r
        }
    }
}
