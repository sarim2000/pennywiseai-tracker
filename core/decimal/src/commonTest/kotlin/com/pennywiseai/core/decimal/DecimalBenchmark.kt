package com.pennywiseai.core.decimal

import kotlin.random.Random
import kotlin.test.Test
import kotlin.time.measureTime

/**
 * Rough timings of the hot money operations, for the S2 decision record. Off by default:
 *   DECIMAL_BENCH=1 ./gradlew :core:decimal:iosSimulatorArm64Test :core:decimal:testAndroidHostTest --tests '*DecimalBenchmark*'
 */
class DecimalBenchmark {
    @Test
    fun timings() {
        if (testEnv("DECIMAL_BENCH") != "1") return
        val random = Random(1)
        val n = 100_000
        val texts = List(n) { "${random.nextLong(0, 10_000_000)}.${random.nextInt(0, 100).toString().padStart(2, '0')}" }
        val amounts = texts.map(::Decimal)
        val rate = Decimal("0.0119824")
        var sink = 0
        repeat(3) { round ->
            val parse = measureTime { texts.forEach { sink += Decimal(it).scale() } }
            val add = measureTime {
                var total = Decimals.ZERO
                amounts.forEach { total += it }
                sink += total.scale()
            }
            val compare = measureTime { for (i in 1 until n) sink += amounts[i].compareTo(amounts[i - 1]) }
            val string = measureTime { amounts.forEach { sink += it.toString().length } }
            val convert = measureTime { amounts.forEach { sink += (it * rate).setScale(2, RoundingMode.HALF_EVEN).scale() } }
            val hash = measureTime { sink += amounts.mapTo(HashSet()) { it.stripTrailingZeros() }.size }
            println(
                "DecimalBenchmark round $round, $n each (ms): parse ${parse.inWholeMilliseconds}, add ${add.inWholeMilliseconds}, " +
                    "compareTo ${compare.inWholeMilliseconds}, toString ${string.inWholeMilliseconds}, " +
                    "multiply+setScale ${convert.inWholeMilliseconds}, stripTrailingZeros+hash ${hash.inWholeMilliseconds} [$sink]",
            )
        }
    }
}
