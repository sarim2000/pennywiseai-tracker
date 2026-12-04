package com.pennywiseai.core.decimal

/**
 * The text of src/commonTest/golden/[name]. The tables there are written on the JVM by the
 * real JDK (see the generators in androidHostTest) and read here on every target, the way
 * parser-core's IosParityTest reads ios-parity.tsv.
 */
expect fun readGolden(name: String): String

/** An environment variable of the test process (on iOS, passed in as SIMCTL_CHILD_[name]). */
expect fun testEnv(name: String): String?

/** One golden row: the operation, its arguments, and the JVM's answer (the last column). */
class GoldenRow(val op: String, val args: List<String>, val expected: String) {
    override fun toString(): String = "$op ${args.joinToString(" ") { "«$it»" }}"
}

fun goldenRows(name: String): List<GoldenRow> = readGolden(name).lines()
    .filter { it.isNotEmpty() && !it.startsWith("#") }
    .map { line ->
        val cells = line.split('\t').map(::unescapeCell)
        GoldenRow(cells.first(), cells.subList(1, cells.size - 1), cells.last())
    }

fun escapeCell(s: String): String = buildString {
    for (c in s) {
        when (c) {
            '\\' -> append("\\\\")
            '\t' -> append("\\t")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            else -> append(c)
        }
    }
}

fun unescapeCell(s: String): String {
    if ('\\' !in s) return s
    return buildString {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                append(
                    when (s[i + 1]) {
                        't' -> '\t'
                        'n' -> '\n'
                        'r' -> '\r'
                        else -> s[i + 1]
                    },
                )
                i += 2
            } else {
                append(c)
                i++
            }
        }
    }
}

/** Runs every row and fails with all the rows whose answer differs from the JVM's. */
fun assertGolden(name: String, minRows: Int, evaluate: (GoldenRow) -> String) {
    val rows = goldenRows(name)
    val mismatches = rows.mapNotNull { row ->
        val actual = evaluate(row)
        if (actual == row.expected) null else "$row\n  jvm:  ${row.expected}\n  here: $actual"
    }
    kotlin.test.assertTrue(rows.size >= minRows, "only ${rows.size} rows in $name")
    kotlin.test.assertTrue(
        mismatches.isEmpty(),
        "${mismatches.size}/${rows.size} rows of $name differ from the JVM:\n" + mismatches.take(200).joinToString("\n"),
    )
}

/** An exception as a platform-neutral answer. */
fun outcome(block: () -> String): String = try {
    block()
} catch (e: NumberFormatException) {
    "NumberFormatException"
} catch (e: ArithmeticException) {
    "ArithmeticException"
} catch (e: IllegalArgumentException) {
    "IllegalArgumentException"
}
