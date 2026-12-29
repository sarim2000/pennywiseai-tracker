package com.pennywiseai.core.decimal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith

/**
 * Scales at the Int bounds and powers of ten too large to build: the JDK checks the
 * scale before it does the work, and throws or saturates. On the JVM these run against
 * BigDecimal itself, so each expectation is the JDK's.
 */
class DecimalEdgeTest {
    private val max = Int.MAX_VALUE
    private val min = Int.MIN_VALUE

    private fun assertZeroAt(scale: Int, actual: Decimal) {
        assertEquals(0, actual.signum())
        assertEquals(scale, actual.scale())
    }

    @Test
    fun largePowersOfTenAreExact() {
        assertEquals("1" + "0".repeat(5000), Decimal("1E+5000").setScale(0).toPlainString())
        assertEquals("-7" + "0".repeat(4321) + ".0", Decimal("-7E+4321").setScale(1).toPlainString())
        assertEquals("1E+4999", Decimal("1" + "0".repeat(4999)).stripTrailingZeros().toString())
    }

    @Test
    fun addAlignsScalesBeyondIntRange() {
        assertFailsWith<ArithmeticException> { decimalOf(1, min) + decimalOf(1, max) }
        assertFailsWith<ArithmeticException> { decimalOf(1, max) + decimalOf(1, min) }
        assertFailsWith<ArithmeticException> { decimalOf(1, min) - decimalOf(1, max) }
        // Only the operand that is raised has to fit: a zero one is left as zero.
        assertEquals(decimalOf(1, max), decimalOf(0, min) + decimalOf(1, max))
        assertEquals(decimalOf(1, max), decimalOf(1, max) + decimalOf(0, min))
        assertEquals(decimalOf(-1, max), decimalOf(0, min) - decimalOf(1, max))
    }

    @Test
    fun multiplyChecksTheScaleAgainstTheReceiver() {
        assertFailsWith<ArithmeticException> { decimalOf(1, max).multiply(decimalOf(0, 1)) }
        assertFailsWith<ArithmeticException> { decimalOf(1, min).multiply(decimalOf(0, -1)) }
        assertZeroAt(max, decimalOf(0, max).multiply(decimalOf(1, 1)))
        assertZeroAt(min, decimalOf(0, min).multiply(decimalOf(5, -1)))
    }

    @Test
    fun divideToAScaleBeyondIntRange() {
        assertFailsWith<ArithmeticException> { decimalOf(1, min).divide(decimalOf(1, 1), max, RoundingMode.UNNECESSARY) }
        assertFailsWith<ArithmeticException> { decimalOf(1, max).divide(decimalOf(1, 0), -2, RoundingMode.DOWN) }
        assertZeroAt(max, decimalOf(0, min).divide(decimalOf(1, 1), max, RoundingMode.DOWN))
        assertZeroAt(max, decimalOf(0, 0).divide(decimalOf(1, min), max, RoundingMode.DOWN))
        assertEquals("0.50", decimalOf(1, 0).divide(decimalOf(2, 0), 2, RoundingMode.UNNECESSARY).toString())
    }

    @Test
    fun exactDivideNearIntRange() {
        assertEquals("0.5", decimalOf(1, max).divide(decimalOf(2, max)).toString())
        assertEquals("0.5", decimalOf(1, min).divide(decimalOf(2, min)).toString())
        // 5 at the lowest scale would fit, but the preferred scale is one below it.
        assertFailsWith<ArithmeticException> { decimalOf(1, min).divide(decimalOf(2, 1)) }
        assertFailsWith<ArithmeticException> { decimalOf(1, min).divide(decimalOf(1, 1)) }
        assertFailsWith<ArithmeticException> { decimalOf(1, max).divide(decimalOf(1, -1)) }
        // The quotient's own scale would fit; the JDK's longer working one doesn't.
        assertFailsWith<ArithmeticException> { decimalOf(1, max).divide(decimalOf(1, 0)) }
        assertEquals(decimalOf(1, max - 5), decimalOf(1, max - 5).divide(decimalOf(1, 0)))
        assertZeroAt(min, decimalOf(0, min).divide(decimalOf(1, 1)))
    }

    @Test
    fun powChecksTheScaleBeforeComputing() {
        // 9^999999999 has almost a billion digits; the JDK throws without computing it.
        assertFailsWith<ArithmeticException> { decimalOf(9, 10).pow(999_999_999) }
        assertFailsWith<ArithmeticException> { decimalOf(1, max).pow(2) }
        assertZeroAt(max, decimalOf(0, 3).pow(999_999_999))
        assertEquals("1", decimalOf(5, max).pow(0).toString())
        assertEquals("1.21", decimalOf(11, 1).pow(2).toString())
    }

    @Test
    fun setScaleBeyondIntRange() {
        assertEquals(decimalOf(0, -1), decimalOf(0, max).setScale(-1))
        assertZeroAt(max, decimalOf(0, min).setScale(max))
        assertEquals("0E+1", decimalOf(0, max).setScale(-1).toString())
        assertFailsWith<ArithmeticException> { decimalOf(1, max).setScale(-1, RoundingMode.DOWN) }
        assertFailsWith<ArithmeticException> { decimalOf(1, min).setScale(max) }
        assertFailsWith<ArithmeticException> { decimalOf(1, 0).setScale(min, RoundingMode.DOWN) }
    }

    @Test
    fun movePointByIntMinValue() {
        assertFailsWith<ArithmeticException> { decimalOf(1, 0).movePointRight(min) }
        assertFailsWith<ArithmeticException> { decimalOf(1, 0).movePointLeft(min) }
        assertZeroAt(max, decimalOf(0, 0).movePointRight(min))
        assertEquals("1000", decimalOf(1, 0).movePointRight(3).toString())
        assertEquals("0.001", decimalOf(1, 0).movePointLeft(3).toString())
    }

    @Test
    fun toPlainStringRejectsWhatCannotBeRendered() {
        assertEquals("1000", Decimal("1E+3").toPlainString())
        assertEquals("-1000", Decimal("-1E+3").toPlainString())
        assertEquals("0", decimalOf(0, min).toPlainString())
        assertFailsWith<ArithmeticException> { decimalOf(1, min).toPlainString() }
        // 2^31 - 1 zeros after the digit: the JDK sees the length overflow and throws OutOfMemoryError.
        listOf(decimalOf(1, min + 1), decimalOf(-1, max), decimalOf(1, max - 1)).forEach { x ->
            val error = assertFails { x.toPlainString() }
            assertEquals("OutOfMemoryError", error::class.simpleName, "$x")
        }
    }

    @Test
    fun toLongIsZeroForAFractionWithoutBuildingThePower() {
        assertEquals(0L, Decimal("1E-1000000000").toLong())
        assertEquals(0, Decimal("-9E-1000000000").toInt())
        assertEquals(0L, decimalOf(5, max).toLong())
        assertEquals(0L, Decimal("0.999").toLong())
        assertEquals(12L, Decimal("12.9").toLong())
        assertEquals(-12, Decimal("-12.9").toInt())
        assertEquals(0L, decimalOf(1, -64).toLong())
    }
}
