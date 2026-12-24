package com.pennywiseai.tracker.domain.model

import java.math.BigDecimal

/**
 * The text of an amount field that also takes a sum ("120+35"), typed with the
 * operator row above the keyboard. Kept in one form whatever was typed: ASCII
 * digits, '.' as the point, and the operators `+ − × ÷`, so [AmountExpression]
 * reads it and a plain amount is still a plain number.
 */
object AmountInput {
    const val OPERATORS = "+−×÷"

    private val OPERAND = Regex("""\d*\.?\d*""")

    fun hasOperator(text: String): Boolean = text.any { it in OPERATORS }

    /**
     * [input] in the field's form, or null to turn the keystroke away: something
     * that isn't a digit, point or operator, two points in one number, an operator
     * first or straight after another, or a sum past [AmountExpression.MAX_LENGTH].
     *
     * Each number is judged alone. Its decimal mark D is ',' where [decimalComma], else '.';
     * the other of the two is the grouping mark G (Arabic '٫' is always D, '٬' always G).
     * With no G, D is the point. With a G, the number is kept only if it is fully grouped
     * (`1,234,567` or Indian `12,34,567`, then optionally D and digits) and the G's are
     * dropped; anything else (`12,75`, `1,2`, `12,` in en) is refused, never read as a
     * different amount. Where [decimalComma], a lone '.' (no ',') stays the point, so
     * `12.5` works and `1.234` stays 1.234 (ambiguous, kept as before).
     *
     * With [allowNegative] (an overdrawn bank balance), one leading `−` is the amount's sign.
     */
    fun normalize(input: String, decimalComma: Boolean, allowNegative: Boolean = false): String? {
        val d = if (decimalComma) ',' else '.'
        val g = if (decimalComma) '.' else ','
        val out = StringBuilder()
        val operand = StringBuilder()
        fun flush(): Boolean {
            out.append(operand(operand.toString(), d, g) ?: return false)
            operand.setLength(0)
            return true
        }
        for (c in input) {
            val op = when (c) {
                '+' -> '+'
                '-', '−' -> '−'
                '*', '×' -> '×'
                '/', '÷' -> '÷'
                else -> null
            }
            when {
                op != null -> { if (!flush()) return null; out.append(op) }
                c == '٫' -> operand.append(d)
                c == '٬' -> operand.append(c)
                c == ',' || c == '.' -> operand.append(c)
                Character.isDigit(c) -> operand.append('0' + Character.digit(c, 10))
                else -> return null
            }
        }
        if (!flush()) return null
        val text = out.toString()
        val body = if (allowNegative) text.removePrefix("−") else text
        if (!hasOperator(body)) return text.takeIf { OPERAND.matches(body) }
        if (text.length > AmountExpression.MAX_LENGTH || body.first() in OPERATORS) return null
        val operands = body.split(*OPERATORS.toCharArray())
        // Only the last operand may still be empty: "12+" is being typed, "12++" isn't a sum.
        if (operands.dropLast(1).any { it.isEmpty() }) return null
        return text.takeIf { operands.all { OPERAND.matches(it) } }
    }

    /** One number as typed (digits, [d], [g]) in the field's form, or null if its [g] makes it ambiguous. */
    private fun operand(s: String, d: Char, g: Char): String? = when {
        // '٬' only ever groups: never the lone '.' a comma locale reads as the point.
        '٬' in s -> s.replace('٬', g).takeIf { g !in s && grouped(it, d, g) }?.replace(g.toString(), "")?.replace(d, '.')
        g !in s -> s.replace(d, '.')
        // Comma locales: a lone '.' with no ',' is the point, as the keypad's '.' key types it.
        d == ',' && d !in s && s.count { it == g } == 1 -> s
        else -> {
            if (grouped(s, d, g)) s.replace(g.toString(), "").replace(d, '.') else null
        }
    }

    private fun grouped(s: String, d: Char, g: Char): Boolean {
        val gm = Regex.escape(g.toString())
        val dm = Regex.escape(d.toString())
        return Regex("""(\d{1,3}($gm\d{3})+|\d{1,2}($gm\d{2})*$gm\d{3})($dm\d*)?""").matches(s)
    }

    /**
     * [text] with [operator] added at the end, replacing an operator already there
     * so a mistyped one is simply changed. Unchanged while empty: a sum starts with a number,
     * or with [allowNegative], `−` as the amount's sign.
     */
    fun append(text: String, operator: Char, allowNegative: Boolean = false): String = when {
        text.isEmpty() || (allowNegative && text == "−") -> if (allowNegative && operator == '−') "−" else text
        text.last() in OPERATORS -> text.dropLast(1) + operator
        text.length >= AmountExpression.MAX_LENGTH -> text
        else -> text + operator
    }

    /** What [text] comes to, rounded to [fractionDigits]: a plain amount or a finished sum, else null. */
    fun value(text: String, fractionDigits: Int): BigDecimal? =
        if (hasOperator(text)) AmountExpression.evaluate(text, fractionDigits) else text.toBigDecimalOrNull()

    /**
     * A sum folded into its result ("120+35" → "155"), leaving a trailing operator out;
     * null when [text] isn't a sum, or doesn't come to an amount above zero (or zero with [allowZero],
     * any amount with [allowNegative]).
     */
    fun fold(text: String, fractionDigits: Int, allowNegative: Boolean = false, allowZero: Boolean = false): String? {
        if (!hasOperator(text)) return null
        val finished = text.trimEnd { it in OPERATORS }
        val result = value(finished, fractionDigits)?.takeIf { isAmount(it, allowNegative, allowZero) } ?: return null
        return result.stripTrailingZeros().toPlainString()
    }

    /**
     * The plain amount [text] hands on: itself, or what a sum comes to so far ("120+" is 120),
     * or empty when that isn't an amount above zero (or zero with [allowZero], any amount with [allowNegative]).
     */
    fun comesTo(text: String, fractionDigits: Int, allowNegative: Boolean = false, allowZero: Boolean = false): String {
        // "−500" is a signed amount, not a sum: handed on as typed, as "500" is (a lone "−" isn't one).
        val unsigned = if (allowNegative) text.removePrefix("−") else text
        if (unsigned != text && !hasOperator(unsigned)) return if (unsigned.isEmpty()) "" else "-$unsigned"
        if (!hasOperator(text)) return text
        val finished = text.trimEnd { it in OPERATORS }
        return value(finished, fractionDigits)?.takeIf { isAmount(it, allowNegative, allowZero) }?.toPlainString().orEmpty()
    }

    /** Whether a sum may come to [result]: above zero, or also zero or below where the field takes them. */
    fun isAmount(result: BigDecimal, allowNegative: Boolean, allowZero: Boolean): Boolean =
        allowNegative || result.signum() > 0 || (allowZero && result.signum() == 0)
}
