package com.pennywiseai.spike

import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File

private fun deviceDir(): File = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
    .resolve("s4-${System.nanoTime()}").apply { mkdirs() }

/** The app's driver: the system SQLite, through SQLiteDatabase's own pool. */
class AndroidDriverTest : DriverBehaviour() {
    private val dir = deviceDir()
    override val driver = AndroidSQLiteDriver()
    override val driverName = "AndroidSQLiteDriver, device"
    override fun databasePath(name: String) = dir.resolve(name).absolutePath

    // SQLiteDatabase nests by marking the outer transaction failed: everything rolls back, silently.
    override val expectedNestedFailure = "threw=null kept=[]"
}

/** The bundled SQLite on the same device, to separate driver from platform. */
class BundledDeviceDriverTest : DriverBehaviour() {
    private val dir = deviceDir()
    override val driver = BundledSQLiteDriver()
    override val driverName = "bundled, device"
    override fun databasePath(name: String) = dir.resolve(name).absolutePath

    // Room's own pool nests with a SAVEPOINT: only the inner block rolls back.
    override val expectedNestedFailure = "threw=null kept=[spike outer 1, spike outer 2]"
}
