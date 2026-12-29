package com.pennywiseai.core.decimal

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Identities that hold for BigDecimal, over random values far past the golden table's count. */
class DecimalPropertyTest {
    private val random = Random(7)

    private fun randomDecimal(): Decimal {
        val digits = if (random.nextInt(5) == 0) random.nextInt(19, 40) else random.nextInt(1, 19)
        val unscaled = buildString {
            if (random.nextBoolean()) append('-')
            repeat(digits) { append('0' + random.nextInt(10)) }
        }
        return Decimal("${unscaled}E${random.nextInt(-12, 8)}")
    }

    @Test
    fun identitiesHold() {
        repeat(20_000) {
            val a = randomDecimal()
            val b = randomDecimal()
            assertEquals(a, Decimal(a.toString()), "toString round trip of $a")
            assertEquals(a.hashCode(), Decimal(a.toString()).hashCode())
            assertEquals(0, Decimal(a.toPlainString()).compareTo(a), "toPlainString of $a")
            assertEquals(0, a.stripTrailingZeros().compareTo(a))
            assertEquals(0, (a + b - b).compareTo(a), "$a + $b - $b")
            assertEquals(maxOf(a.scale(), b.scale()), (a + b).scale())
            assertEquals(a.compareTo(b).coerceIn(-1, 1), (a - b).signum(), "compare $a $b")
            assertEquals(a == b, a.compareTo(b) == 0 && a.scale() == b.scale())
            assertEquals(a, a.setScale(a.scale() + 3).setScale(a.scale()))
            if (b.signum() != 0) {
                val q = a.divide(b, 0, RoundingMode.DOWN)
                val r = a.remainder(b)
                assertEquals(0, (q * b + r).compareTo(a), "$a = $q × $b + $r")
                assertTrue(r.abs() < b.abs() && (r.signum() == 0 || r.signum() == a.signum()), "remainder $a % $b = $r")
            }
        }
    }
}
