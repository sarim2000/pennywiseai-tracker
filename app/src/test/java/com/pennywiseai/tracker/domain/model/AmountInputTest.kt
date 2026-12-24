package com.pennywiseai.tracker.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AmountInputTest {

    @Test
    fun `digits from an Arabic keyboard become an amount`() {
        assertEquals("3.5", AmountInput.normalize("٣٫٥", decimalComma = false))
        assertEquals("1250", AmountInput.normalize("١٬٢٥٠", decimalComma = false))
        assertEquals("", AmountInput.normalize("", decimalComma = false))
    }

    @Test
    fun `a comma is a decimal point only where the locale writes it so`() {
        // en-IN: "1,250" is twelve hundred and fifty, not 1.25.
        assertEquals("1250", AmountInput.normalize("1,250", decimalComma = false))
        assertEquals("12.750", AmountInput.normalize("12,750", decimalComma = true))
        assertNull(AmountInput.normalize("1,2,3", decimalComma = true))
    }

    @Test
    fun `a separator is dropped only from a fully grouped number, else refused`() {
        val en = listOf(
            "12,75" to null, "1,2" to null, "12," to null, "12,34" to null, "1,234,56" to null,
            "1,234" to "1234", "1,234.56" to "1234.56", "1,23,456.78" to "123456.78",
            "12.75" to "12.75", "12.5+1" to "12.5+1", "1,234+5" to "1234+5", "12,5+1" to null,
        )
        for ((i, o) in en) assertEquals("en $i", o, AmountInput.normalize(i, decimalComma = false))
        val de = listOf(
            "12,5" to "12.5", "12.5" to "12.5", "1.234,56" to "1234.56",
            "1.234.567,8" to "1234567.8", "1,234.56" to null, "1.234" to "1.234", "1.234.567" to "1234567", "1.2.3" to null,
            "1.234,56+1,5" to "1234.56+1.5",
        )
        for ((i, o) in de) assertEquals("de $i", o, AmountInput.normalize(i, decimalComma = true))
        assertEquals("1234.5", AmountInput.normalize("١٬٢٣٤٫٥", decimalComma = false))
        // '٬' groups in every locale: never the point, and never mixed with the locale's own mark.
        assertEquals("1234", AmountInput.normalize("١٬٢٣٤", decimalComma = true))
        assertEquals("1234.5", AmountInput.normalize("١٬٢٣٤٫٥", decimalComma = true))
        assertNull(AmountInput.normalize("١٬٢", decimalComma = true))
        assertNull(AmountInput.normalize("1٬234.567,8", decimalComma = true))
    }

    @Test
    fun `a second decimal point or a letter is refused`() {
        assertNull(AmountInput.normalize("1.2.3", decimalComma = false))
        assertNull(AmountInput.normalize("1٫2.", decimalComma = false))
        assertNull(AmountInput.normalize("-5", decimalComma = false))
        assertNull(AmountInput.normalize("5a", decimalComma = false))
    }

    @Test
    fun `sums take the keyboard's ASCII operators in the bar's form`() {
        assertEquals("120+35", AmountInput.normalize("120+35", decimalComma = false))
        assertEquals("10−2×3÷4", AmountInput.normalize("10-2*3/4", decimalComma = false))
        assertEquals("12+", AmountInput.normalize("12+", decimalComma = false))
    }

    @Test
    fun `a sum can't start with an operator or have two in a row`() {
        assertNull(AmountInput.normalize("+12", decimalComma = false))
        assertNull(AmountInput.normalize("−12", decimalComma = false))
        assertNull(AmountInput.normalize("12++3", decimalComma = false))
        assertNull(AmountInput.normalize("1.2.3+4", decimalComma = false))
    }

    @Test
    fun `an operator is added at the end, replacing one already there`() {
        assertEquals("12+", AmountInput.append("12", '+'))
        assertEquals("12×", AmountInput.append("12+", '×'))
        assertEquals("", AmountInput.append("", '+'))
    }

    @Test
    fun `value reads a plain amount or a finished sum`() {
        assertEquals("155.00", AmountInput.value("120+35", 2)?.toPlainString())
        assertEquals("12.5", AmountInput.value("12.5", 2)?.toPlainString())
        assertNull(AmountInput.value("12+", 2))
        assertTrue(AmountInput.hasOperator("1÷2"))
        assertFalse(AmountInput.hasOperator("12.5"))
    }

    @Test
    fun `fold gives the result, ignoring a trailing operator, only above zero`() {
        assertEquals("155", AmountInput.fold("120+35", 2))
        assertEquals("72.5", AmountInput.fold("12.5+30×2", 2))
        assertEquals("12", AmountInput.fold("12+", 2))
        assertEquals("3.33", AmountInput.fold("10÷3", 2))
        assertNull(AmountInput.fold("5−5", 2))
        assertNull(AmountInput.fold("5÷0", 2))
        assertNull(AmountInput.fold("12", 2))
    }

    @Test
    fun `a sum can come to zero only where allowed`() {
        assertEquals("0.00", AmountInput.comesTo("50−50", 2, allowZero = true))
        assertEquals("0", AmountInput.fold("50−50", 2, allowZero = true))
        assertEquals("", AmountInput.comesTo("50−60", 2, allowZero = true))
        assertNull(AmountInput.fold("50−60", 2, allowZero = true))
        assertEquals("", AmountInput.comesTo("50−50", 2))
    }

    @Test
    fun `an overdrawn balance can be negative only where allowed`() {
        fun typed(text: String) = AmountInput.normalize(text, decimalComma = false, allowNegative = true)
        fun result(text: String) = AmountInput.comesTo(text, 2, allowNegative = true)

        assertEquals("−", typed("-"))
        assertEquals("−500", typed("-500"))
        assertEquals("-500", result(typed("-500")!!))
        // A plain signed amount isn't a sum, so it's handed on as the same amount unsigned would be.
        assertEquals("-1000000000000000", result("−1000000000000000"))
        assertEquals("1000000000000000", result("1000000000000000"))
        assertEquals("-500.00", result(typed("200-700")!!))
        assertEquals("-500", AmountInput.fold("200−700", 2, allowNegative = true))
        assertEquals("5", result(typed("5-")!!))
        assertNull(typed("--5"))
        assertEquals("", result("−"))
        assertEquals("−", AmountInput.append("", '−', allowNegative = true))
        assertEquals("", AmountInput.append("", '−'))

        // Off (every other amount field): no leading minus, and a sum below zero is no amount.
        assertNull(AmountInput.normalize("-500", decimalComma = false))
        assertEquals("", AmountInput.comesTo("200−700", 2))
        assertNull(AmountInput.fold("200−700", 2))
    }
}
