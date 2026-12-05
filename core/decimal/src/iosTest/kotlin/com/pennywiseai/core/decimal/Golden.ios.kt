package com.pennywiseai.core.decimal

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.stringWithContentsOfFile
import platform.posix.getenv

/** The simulator reads the host's file: build.gradle.kts passes the directory as SIMCTL_CHILD_GOLDEN_DIR. */
@OptIn(ExperimentalForeignApi::class)
actual fun readGolden(name: String): String {
    val dir = getenv("GOLDEN_DIR")?.toKString() ?: error("GOLDEN_DIR not set (see core/decimal/build.gradle.kts)")
    return NSString.stringWithContentsOfFile("$dir/$name", NSUTF8StringEncoding, null) ?: error("Can't read $dir/$name")
}

@OptIn(ExperimentalForeignApi::class)
actual fun testEnv(name: String): String? = getenv(name)?.toKString()
