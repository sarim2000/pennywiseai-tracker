package com.pennywiseai.core.decimal.money

import com.pennywiseai.core.decimal.Decimal
import com.pennywiseai.core.decimal.Decimals
import com.pennywiseai.core.decimal.plus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

// Spike S2: app/.../utils/Money.kt and MoneyTotals.kt on Decimal, minus Money.format (which
// needs CurrencyFormatter, java.text-bound until M2.4). The tests are CurrencyFormatterTest's
// sumByCurrency / Money cases, plus the scales a total keeps.

data class Money(val amount: Decimal, val currency: String) {
    operator fun plus(other: Money): Money {
        require(currency.equals(other.currency, ignoreCase = true)) {
            "Cannot add Money in different currencies ($currency + ${other.currency}); total per-currency instead"
        }
        return Money(amount + other.amount, currency)
    }

    val isPositive: Boolean get() = amount.signum() > 0

    companion object {
        fun zero(currency: String) = Money(Decimals.ZERO, currency)
    }
}

inline fun <T> Iterable<T>.sumByCurrency(
    currencySelector: (T) -> String,
    amountSelector: (T) -> Decimal,
): Map<String, Money> =
    groupBy(currencySelector)
        .mapValues { (currency, items) ->
            items.fold(Money.zero(currency)) { acc, item ->
                acc + Money(amountSelector(item), currency)
            }
        }

class MoneyTotalsTest {
    private data class Row(val amount: Decimal, val currency: String)

    @Test
    fun sumByCurrencyBucketsPerCurrencyInsteadOfFoldingIntoOne() {
        val rows = listOf(Row(Decimal(100), "USD"), Row(Decimal(500), "USD"), Row(Decimal(1250), "INR"))
        val totals = rows.sumByCurrency({ it.currency }, { it.amount })
        assertEquals(Decimal(600), totals["USD"]?.amount)
        assertEquals(Decimal(1250), totals["INR"]?.amount)
        assertEquals(2, totals.size, "a mixed list must stay split by currency")
    }

    @Test
    fun moneyRefusesToAddTwoDifferentCurrencies() {
        val e = assertFailsWith<IllegalArgumentException> { Money(Decimal(500), "INR") + Money(Decimal(10), "USD") }
        assertTrue(e.message!!.contains("INR") && e.message!!.contains("USD"))
    }

    @Test
    fun moneyAddsWithinTheSameCurrency() {
        assertEquals(Money(Decimal(600), "USD"), Money(Decimal(100), "USD") + Money(Decimal(500), "USD"))
        assertEquals(Money(Decimal("1.50"), "usd"), Money(Decimal("1"), "usd") + Money(Decimal("0.50"), "USD"))
    }

    @Test
    fun aTotalKeepsTheWidestScaleItAdded() {
        val rows = listOf(Row(Decimal("100.50"), "JOD"), Row(Decimal("0.5"), "JOD"), Row(Decimal("1.235"), "JOD"), Row(Decimal("1E+3"), "JOD"))
        val total = rows.sumByCurrency({ it.currency }, { it.amount }).getValue("JOD").amount
        assertEquals("1102.235", total.toString())
        // Equal value, different scale: Money's data-class equals is BigDecimal's, scale and all.
        assertTrue(Money(Decimal("600.00"), "USD") != Money(Decimal(600), "USD"))
        assertEquals(0, Decimal("600.00").compareTo(Decimal(600)))
    }
}
