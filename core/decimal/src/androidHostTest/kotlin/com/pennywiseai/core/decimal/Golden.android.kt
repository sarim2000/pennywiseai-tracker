package com.pennywiseai.core.decimal

import java.io.File

/** The golden directory; build.gradle.kts passes its absolute path. */
val goldenDir: File get() = File(System.getProperty("pennywise.golden.dir") ?: "src/commonTest/golden")

actual fun readGolden(name: String): String = File(goldenDir, name).readText()

actual fun testEnv(name: String): String? = System.getenv(name)

/** Writes a golden table; the generators run only with GOLDEN_REGEN=1. */
fun writeGolden(name: String, header: List<String>, rows: List<List<String>>) {
    File(goldenDir, name).writeText(
        buildString {
            header.forEach { append("# ").append(it).append('\n') }
            rows.forEach { append(it.joinToString("\t", transform = ::escapeCell)).append('\n') }
        },
    )
}

val regenerating: Boolean get() = System.getenv("GOLDEN_REGEN") == "1"
