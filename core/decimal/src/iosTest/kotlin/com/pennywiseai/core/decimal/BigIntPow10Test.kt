package com.pennywiseai.core.decimal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** [BigInt.pow10] past its table: computed by squaring, so its depth doesn't grow with the exponent. */
class BigIntPow10Test {
    @Test
    fun everyExponentAroundTheTableAndBeyond() {
        (0..200).plus(listOf(389, 390, 391, 1000, 4096, 9999, 20_000)).forEach { n ->
            assertEquals("1" + "0".repeat(n), BigInt.pow10(n).toString(), "10^$n")
        }
    }

    @Test
    fun negativeExponentIsRejected() {
        assertFailsWith<IllegalArgumentException> { BigInt.pow10(-1) }
    }
}
