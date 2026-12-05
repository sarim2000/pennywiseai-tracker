package com.pennywiseai.core.decimal

import java.math.BigDecimal
import java.math.BigInteger
import kotlin.random.Random
import kotlin.test.Test

/**
 * Writes src/commonTest/golden/decimal.tsv from the JDK's BigDecimal (on the JVM, [DecimalOps]
 * runs `java.math.BigDecimal` itself). Off by default; regenerate with
 *   GOLDEN_REGEN=1 ./gradlew :core:decimal:testAndroidHostTest --tests '*GoldenGenerator*'
 */
class DecimalGoldenGenerator {
    private val random = Random(20261204)
    private val modes = RoundingMode.entries.map { it.name }

    @Test
    fun regenerate() {
        if (!regenerating) return
        val values = HAND_PICKED + List(450) { randomValue() }
        val rows = mutableListOf<List<String>>()
        fun row(op: String, vararg args: String) {
            rows += listOf(op, *args, DecimalOps.evaluate(op, args.toList()))
        }

        (values + INVALID).forEach { row("parse", it) }
        (INVALID + HAND_PICKED).forEach { row("orNull", it) }
        listOf(0L, 1L, -1L, 10L, 11L, Long.MAX_VALUE, Long.MIN_VALUE, Int.MAX_VALUE + 1L, 4_294_967_296L).forEach { row("long", it.toString()) }
        listOf(0, 7, -7, Int.MAX_VALUE, Int.MIN_VALUE).forEach { row("int", it.toString()) }
        repeat(40) { row("valueOf", random.nextLong().shr(random.nextInt(64)).toString(), random.nextInt(-6, 12).toString()) }
        (DOUBLES + List(1000) { randomDouble() }).forEach { row("double", it.toRawBits().toULong().toString(16)) }

        val pairs = HAND_PAIRS + List(320) { randomValue() to randomValue() } + List(100) { randomValue() to terminatingDivisor() }
        pairs.forEach { (a, b) ->
            row("add", a, b)
            row("subtract", a, b)
            row("multiply", a, b)
            row("compare", a, b)
            row("max", a, b)
            row("min", a, b)
            row("divide", a, b)
            row("divideMode", a, b, modes.random(random))
            repeat(2) { row("divideScale", a, b, random.nextInt(-4, 16).toString(), modes.random(random)) }
            row("div", a, b)
            row("remainder", a, b)
        }

        HALF_CASES.forEach { v ->
            listOf(-1, 0, 1, 2).forEach { scale ->
                modes.forEach { row("setScale", v, scale.toString(), it) }
                row("setScale", v, scale.toString(), "-")
            }
        }
        // A scale near Int.MIN_VALUE would expand to billions of digits.
        values.filter { v -> parsed(v)?.let { kotlin.math.abs(it.scale()) < 2000 } == true }.forEach { v ->
            repeat(2) { row("setScale", v, random.nextInt(-4, 10).toString(), modes.random(random)) }
            row("movePointLeft", v, random.nextInt(-6, 7).toString())
            row("movePointRight", v, random.nextInt(-6, 7).toString())
        }
        values.filter { v -> parsed(v)?.let { it.precision() <= 8 && kotlin.math.abs(it.scale()) < 50 } == true }.forEach { v ->
            listOf(0, 1, 3).forEach { row("pow", v, it.toString()) }
        }

        writeGolden(
            "decimal.tsv",
            listOf(
                "Written by DecimalGoldenGenerator from java.math.BigDecimal (JDK ${System.getProperty("java.version")}). Do not edit.",
                "Columns: op, arguments, the JDK's answer. See DecimalOps for what each op answers.",
            ),
            rows,
        )
    }

    /** Mostly amount-sized values, some long ones, every scale from -12 to 20, in each text form BigDecimal reads. */
    private fun randomValue(): String {
        if (random.nextInt(20) == 0) return listOf("0", "0.00", "0E+3", "0E-9", "-0.0").random(random)
        val digits = when (random.nextInt(10)) {
            in 0..2 -> random.nextInt(1, 4)
            in 3..7 -> random.nextInt(4, 13)
            8 -> random.nextInt(13, 26)
            else -> random.nextInt(26, 45)
        }
        val unscaled = BigInteger(buildString { repeat(digits) { append('0' + random.nextInt(10)) } })
        val scale = when (random.nextInt(10)) {
            in 0..5 -> random.nextInt(0, 5)
            in 6..7 -> random.nextInt(5, 21)
            else -> random.nextInt(-12, 0)
        }
        val value = BigDecimal(if (random.nextBoolean()) unscaled else unscaled.negate(), scale)
        return when (random.nextInt(8)) {
            0 -> value.toPlainString()
            1 -> value.toString().lowercase()
            2 -> "${value.unscaledValue()}e${-scale}"
            3 -> if (value.signum() >= 0) "+$value" else value.toString()
            else -> value.toString()
        }
    }

    /** 2^a·5^b at some scale: a divisor the exact divide() can use. */
    private fun terminatingDivisor(): String {
        var v = BigInteger.ONE
        repeat(random.nextInt(0, 12)) { v = v.multiply(BigInteger.TWO) }
        repeat(random.nextInt(0, 8)) { v = v.multiply(BigInteger.valueOf(5)) }
        if (random.nextBoolean()) v = v.negate()
        return BigDecimal(v, random.nextInt(-3, 6)).toString()
    }

    private fun randomDouble(): Double = when (random.nextInt(3)) {
        0 -> random.nextLong(-10_000_000_00L, 10_000_000_00L) / 100.0
        1 -> random.nextDouble() * 10.0.pow(random.nextInt(-12, 22))
        else -> Double.fromBits(random.nextLong()).takeIf { it.isFinite() } ?: 1.0
    }

    private fun parsed(text: String): BigDecimal? = runCatching { BigDecimal(text) }.getOrNull()

    private fun Double.pow(n: Int) = Math.pow(this, n.toDouble())

    private companion object {
        val HAND_PICKED = listOf(
            "0", "-0", "+0", "0.0", "0.00", "00.000", "1", "1.0", "1.00", "-1.50", "123.4500", "100", "1000",
            "1E+3", "1E3", "1e3", "1e+3", "1E-7", "1E-6", "0.000001", "0.0000001", "0.00000012", "-0E+2", "0E-7",
            "0E+0", "1.23E-10", "-1.23E+10", "4.5E+2", "1.0E+10", "12345.6789E-3", "1.e5", ".5", "5.", "+5", "+.5",
            "-.5", "00012.3400", "000", "12345678901234567890.123456789", "-9223372036854775808",
            "9223372036854775807", "9223372036854775808", "18446744073709551616", "-18446744073709551615",
            "0.1", "0.01", "450.00", "1,000".replace(",", ""), "99999999999999999999999999999999999999",
            "1E+1000", "-1E-1000", "1E+2147483647", "1E-2147483647", "1E-2147483648", "0E+2147483647",
            "123456789012345678", "1234567890123456789", "0.000000000000000001", "7.50", "-7.50", "1.235",
            "\u0661\u0662\u0663", "\u096A\u096B\u0966", "\uFF11\uFF12\uFF13.\uFF14", "1E\u0663", "1\u0663.5",
        )

        val INVALID = listOf(
            "", ".", "-", "+", "+-1", "--1", "e5", "1e", "1e+", "1E-", "1.2.3", " 1", "1 ", "1,000", "0x10", "NaN",
            "Infinity", "-Infinity", "1.0f", "1d", "1E2147483648", "1E-2147483649", "1E99999999999",
            "1E00000000000005", "1E0000000000000000000003", "1_000", "١,٢", "1e1.5", "abc", "1-", "\u00A01",
        )

        val HAND_PAIRS = listOf(
            "1.0" to "1.00", "1" to "1.0", "-0" to "0.00", "0E+3" to "0", "1E+3" to "1000", "1000" to "1E+3",
            "10" to "3", "1" to "3", "-1" to "3", "2" to "3", "1" to "8", "100" to "2", "10" to "4", "1" to "0",
            "0" to "0", "0" to "5", "7.50" to "2.5", "123.4500" to "0.001", "1E-7" to "1E+7", "5.5" to "-2",
            "-5.5" to "2", "0.3" to "0.1", "450.00" to "0.18", "1.235" to "1000", "99.99" to "100", "1" to "1E-10",
            "12345678901234567890.12" to "0.07", "9223372036854775807" to "9223372036854775807",
            "-9223372036854775808" to "-1", "1E+1000" to "1E-1000",
        )

        val HALF_CASES = listOf(
            "2.5", "-2.5", "1.5", "-1.5", "0.5", "-0.5", "2.45", "-2.45", "2.55", "0.005", "-0.005", "5.5", "1.15",
            "1.25", "1.35", "2.675", "-2.675", "0.125", "1.005", "999.995", "-999.995", "1E+3", "1.2345E+2", "0",
            "0.000", "-0E+2", "123.4500", "15", "-15", "25", "0.0049", "0.0051",
        )

        val DOUBLES = listOf(
            0.0, -0.0, 0.1, 0.2, 0.3, 1.0, -1.0, 1e-3, 1e-4, 1e-5, 1e6, 1e7, 1e10, 1e21, 1e22, 123456789.0,
            1234567.0, 12345678.0, 0.001234, 100.5, 448.6, 145.4, 1.0 / 3, 2.0 / 3, Double.MAX_VALUE, Double.MIN_VALUE,
            4.9e-324, 2.2250738585072014E-308, 9007199254740993.0, 1.7976931348623157E308, 5e-324, 0.1 + 0.2,
        )
    }
}
