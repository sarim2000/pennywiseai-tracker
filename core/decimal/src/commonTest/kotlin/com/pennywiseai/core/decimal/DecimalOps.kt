package com.pennywiseai.core.decimal

import kotlin.math.abs

/**
 * The operations the golden table decimal.tsv pins, as text. On the JVM this runs the real
 * BigDecimal (that is how DecimalGoldenGenerator writes the table); on iOS it runs the
 * actual under test.
 */
object DecimalOps {
    fun evaluate(row: GoldenRow): String = evaluate(row.op, row.args)

    fun evaluate(op: String, a: List<String>): String = outcome {
        when (op) {
            "parse" -> describe(Decimal(a[0]))
            "orNull" -> a[0].toDecimalOrNull()?.toString() ?: "null"
            "long" -> describe(Decimal(a[0].toLong()))
            "int" -> describe(Decimal(a[0].toInt()))
            "valueOf" -> decimalOf(a[0].toLong(), a[1].toInt()).let { "$it|${it.scale()}" }
            "double" -> Double.fromBits(a[0].toULong(16).toLong()).toDecimal().toString()
            "add" -> (d(a[0]) + d(a[1])).toString()
            "subtract" -> (d(a[0]) - d(a[1])).toString()
            "multiply" -> (d(a[0]) * d(a[1])).toString()
            "compare" -> d(a[0]).let { x ->
                val y = d(a[1])
                "${x.compareTo(y)}|${x == y}|${x.hashCode() == y.hashCode()}"
            }
            "max" -> d(a[0]).max(d(a[1])).toString()
            "min" -> d(a[0]).min(d(a[1])).toString()
            "divide" -> d(a[0]).divide(d(a[1])).toString()
            "divideMode" -> d(a[0]).divide(d(a[1]), mode(a[2])).toString()
            "divideScale" -> d(a[0]).divide(d(a[1]), a[2].toInt(), mode(a[3])).toString()
            "div" -> (d(a[0]) / d(a[1])).toString()
            "remainder" -> (d(a[0]) % d(a[1])).toString()
            "setScale" -> if (a[2] == "-") d(a[0]).setScale(a[1].toInt()).toString() else d(a[0]).setScale(a[1].toInt(), mode(a[2])).toString()
            "movePointLeft" -> d(a[0]).movePointLeft(a[1].toInt()).let { "$it|${it.scale()}" }
            "movePointRight" -> d(a[0]).movePointRight(a[1].toInt()).let { "$it|${it.scale()}" }
            "pow" -> d(a[0]).pow(a[1].toInt()).toString()
            else -> error("unknown op $op")
        }
    }

    /** Everything a parsed value answers. A huge scale skips the forms that expand it. */
    fun describe(x: Decimal): String {
        val huge = abs(x.scale().toLong()) > 1000
        return listOf(
            x.toString(),
            if (huge) "-" else x.toPlainString(),
            x.scale(),
            x.precision(),
            x.unscaledValueString(),
            x.signum(),
            x.hashCode(),
            outcome { x.stripTrailingZeros().toString() },
            x.negate(),
            x.abs(),
            if (huge) "-" else x.toLong(),
            if (huge) "-" else x.toInt(),
            x.toDouble().toRawBits().toULong().toString(16),
            x.toFloat().toRawBits().toUInt().toString(16),
        ).joinToString("|")
    }

    private fun d(text: String) = Decimal(text)

    private fun mode(name: String) = RoundingMode.valueOf(name)
}
