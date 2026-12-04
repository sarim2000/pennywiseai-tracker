package com.pennywiseai.core.decimal

import kotlin.test.Test

/** Every row of decimal.tsv, written by the JDK's BigDecimal, gives the same answer here. */
class DecimalGoldenTest {
    @Test
    fun matchesTheJdk() = assertGolden("decimal.tsv", minRows = 5_000, evaluate = DecimalOps::evaluate)
}
