package com.pennywiseai.core.decimal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** The BigDecimal behaviour stored data and money code depend on, spelled out. decimal.tsv covers the rest. */
class DecimalScaleTest {
    private fun d(text: String) = Decimal(text)

    @Test
    fun equalsSeesTheScaleAndCompareToDoesNot() {
        assertNotEquals(d("1.0"), d("1.00"))
        assertEquals(0, d("1.0").compareTo(d("1.00")))
        assertEquals(311, d("1.0").hashCode())
        assertEquals(3102, d("1.00").hashCode())
        assertEquals(d("1.00"), d("1.0").setScale(2))
        assertEquals(setOf(d("1.0"), d("1.00")).size, 2)
        assertEquals(0, d("-0").compareTo(d("0.000")))
        assertNotEquals(d("0"), d("0.000"))
    }

    /** The table in java.math.RoundingMode's documentation, to scale 0. */
    @Test
    fun setScaleRoundsLikeTheJdkInEveryMode() {
        val modes = listOf(
            RoundingMode.UP, RoundingMode.DOWN, RoundingMode.CEILING, RoundingMode.FLOOR,
            RoundingMode.HALF_UP, RoundingMode.HALF_DOWN, RoundingMode.HALF_EVEN, RoundingMode.UNNECESSARY,
        )
        val table = mapOf(
            "5.5" to "6 5 6 5 6 5 6 !",
            "2.5" to "3 2 3 2 3 2 2 !",
            "1.6" to "2 1 2 1 2 2 2 !",
            "1.1" to "2 1 2 1 1 1 1 !",
            "1.0" to "1 1 1 1 1 1 1 1",
            "-1.0" to "-1 -1 -1 -1 -1 -1 -1 -1",
            "-1.1" to "-2 -1 -1 -2 -1 -1 -1 !",
            "-1.6" to "-2 -1 -1 -2 -2 -2 -2 !",
            "-2.5" to "-3 -2 -2 -3 -3 -2 -2 !",
            "-5.5" to "-6 -5 -5 -6 -6 -5 -6 !",
        )
        for ((input, row) in table) {
            row.split(' ').zip(modes).forEach { (expected, mode) ->
                if (expected == "!") {
                    assertFailsWith<ArithmeticException>("$input $mode") { d(input).setScale(0, mode) }
                } else {
                    assertEquals(expected, d(input).setScale(0, mode).toString(), "$input $mode")
                }
            }
        }
    }

    @Test
    fun divideRoundsLikeTheJdkInEveryMode() {
        val expected = mapOf(
            RoundingMode.UP to "0.34", RoundingMode.DOWN to "0.33", RoundingMode.CEILING to "0.34",
            RoundingMode.FLOOR to "0.33", RoundingMode.HALF_UP to "0.33", RoundingMode.HALF_DOWN to "0.33",
            RoundingMode.HALF_EVEN to "0.33",
        )
        expected.forEach { (mode, quotient) -> assertEquals(quotient, d("1").divide(d("3"), 2, mode).toString(), "$mode") }
        assertEquals("-0.33", d("-1").divide(d("3"), 2, RoundingMode.CEILING).toString())
        assertEquals("-0.34", d("-1").divide(d("3"), 2, RoundingMode.FLOOR).toString())
        assertEquals("2", d("10").divide(d("4"), 0, RoundingMode.HALF_EVEN).toString())
        assertEquals("3", d("10").divide(d("4"), 0, RoundingMode.HALF_UP).toString())
        assertEquals("-2", d("-10").divide(d("4"), 0, RoundingMode.HALF_DOWN).toString())
        assertEquals("2E+1", d("17").divide(d("1"), -1, RoundingMode.HALF_UP).toString())
        assertFailsWith<ArithmeticException> { d("1").divide(d("3"), 2, RoundingMode.UNNECESSARY) }
        assertFailsWith<ArithmeticException> { d("1").divide(Decimals.ZERO, 2, RoundingMode.UP) }
    }

    @Test
    fun theOperatorsKeepTheStdlibScales() {
        assertEquals("3.305", (d("1.10") + d("2.205")).toString())
        assertEquals("-1.105", (d("1.10") - d("2.205")).toString())
        assertEquals("2.200", (d("1.10") * d("2.0")).toString())
        // `/` keeps the dividend's scale and rounds HALF_EVEN, like the stdlib's BigDecimal.div.
        assertEquals("3.33", (d("10.00") / d("3")).toString())
        assertEquals("2", (d("10") / d("4")).toString())
        assertEquals("0.50", (d("10.50") % d("2")).toString())
        assertEquals("-1.10", (-d("1.10")).toString())
    }

    @Test
    fun exactDivideTerminatesOrThrows() {
        assertEquals("0.125", d("1").divide(d("8")).toString())
        assertEquals("5", d("10").divide(d("2")).toString())
        assertEquals("0.25", d("1.00").divide(d("4")).toString())
        assertEquals("2.50", d("10.00").divide(d("4")).toString())
        assertEquals("1E+2", d("1E+3").divide(d("10")).toString())
        assertFailsWith<ArithmeticException> { d("1").divide(d("3")) }
    }

    @Test
    fun toStringUsesTheJdkExponentForms() {
        mapOf(
            "1E+3" to "1E+3", "1E3" to "1E+3", "1e+3" to "1E+3", "1E-7" to "1E-7", "1E-6" to "0.000001",
            "0.000001" to "0.000001", "0.0000001" to "1E-7", "0.00000012" to "1.2E-7", "-0E+2" to "0E+2",
            "0E-7" to "0E-7", "123.4500" to "123.4500", "4.5E+2" to "4.5E+2", "12345.6789E-3" to "12.3456789",
            "-1.23E+10" to "-1.23E+10", "00012.3400" to "12.3400", ".5" to "0.5", "5." to "5", "+5" to "5",
        ).forEach { (input, text) -> assertEquals(text, d(input).toString(), input) }
        assertEquals("1E+3", d("1000").stripTrailingZeros().toString())
        assertEquals("1000", d("1E+3").toPlainString())
        assertEquals("0", d("0.00").stripTrailingZeros().toString())
        assertEquals("0.00000010", d("1.0E-7").toPlainString())
        assertEquals("0", d("0E+2").toPlainString())
    }

    @Test
    fun everyFormParsesBackToTheSameValueAndScale() {
        listOf("0", "0.00", "1E+3", "-1.50", "123.4500", "1E-7", "0E+2", "99999999999999999999.99", "-0.000000001")
            .map(::d)
            .forEach { x ->
                assertEquals(x, d(x.toString()))
                assertEquals(0, d(x.toPlainString()).compareTo(x))
            }
        listOf("", ".", "1e", "1,000", " 1", "NaN", "0x10", "1.2.3").forEach { bad ->
            assertFailsWith<NumberFormatException>(bad) { d(bad) }
            assertEquals(null, bad.toDecimalOrNull(), bad)
        }
    }

    @Test
    fun conversionsAndConstants() {
        assertEquals("0", Decimals.ZERO.toString())
        assertEquals(0, Decimals.ZERO.scale())
        assertEquals("1.25", decimalOf(125, 2).toString())
        assertEquals("0.1", 0.1.toDecimal().toString())
        assertEquals("1.0E+10", 1e10.toDecimal().toString())
        assertEquals("12345678901234567890", d("12345678901234567890").unscaledValueString())
        assertEquals(-1, d("-1.9").toInt())
        assertEquals(1.5, d("1.50").toDouble())
        assertTrue(d("1E+3").precision() == 1 && d("1000").precision() == 4)
    }
}
