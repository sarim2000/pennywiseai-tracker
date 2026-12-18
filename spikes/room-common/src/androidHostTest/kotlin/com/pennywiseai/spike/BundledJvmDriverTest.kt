package com.pennywiseai.spike

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.nio.file.Files

class BundledJvmDriverTest : DriverBehaviour() {
    private val dir = Files.createTempDirectory("s4").toFile()
    override val driver = BundledSQLiteDriver()
    override val driverName = "bundled, JVM"
    override fun databasePath(name: String) = dir.resolve(name).absolutePath
    override val expectedNestedFailure = "threw=null kept=[spike outer 1, spike outer 2]"
}
