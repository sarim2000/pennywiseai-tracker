package com.pennywiseai.spike

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID

class BundledIosDriverTest : DriverBehaviour() {
    private val dir = NSTemporaryDirectory() + NSUUID().UUIDString
    override val driver = BundledSQLiteDriver()
    override val driverName = "bundled, iOS"
    override fun databasePath(name: String) = "$dir-$name"
    override val expectedNestedFailure = "threw=null kept=[spike outer 1, spike outer 2]"
}
