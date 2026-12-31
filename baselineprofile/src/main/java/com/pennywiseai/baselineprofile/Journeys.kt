package com.pennywiseai.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until

internal const val PACKAGE = "com.pennywiseai.tracker.benchmark"
private const val TIMEOUT_MS = 30_000L
private const val TAB_SETTLE_MS = 3_000L

/** Fewer rows can fit on one screen, and then [scrollTransactions] has nothing to fling. */
private const val MIN_ROWS = 100

/** Only transaction rows have a "category · time" line, which tells them from chips and headers. */
private val LIST_ROW = By.textContains(" · ")

/**
 * Fills the app through its benchmark-only receiver. Run before any Rule resets the profiles.
 * `pennywise.benchmark.rows` and `pennywise.benchmark.days` seed a heavier history.
 */
internal fun seedApp() {
    val args = InstrumentationRegistry.getArguments()
    args.getString("pennywise.benchmark.rows")?.toInt()?.let { rows ->
        require(rows >= MIN_ROWS) { "pennywise.benchmark.rows must be at least $MIN_ROWS so the list scrolls, got $rows" }
    }
    val size = listOf("rows", "days").mapNotNull { key ->
        args.getString("pennywise.benchmark.$key")?.toInt()?.let { " --ei $key $it" }
    }.joinToString("")
    val output = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        .executeShellCommand("am broadcast -f 32 -n $PACKAGE/com.pennywiseai.tracker.benchmark.BenchmarkSeedReceiver$size")
    check("result=-1" in output) { "Seeding failed: $output" }
}

/**
 * Waits for Home with its data, not just its frame: Recent rows appear once transactions load,
 * around when Home reports itself fully drawn. Returning before that can stop the trace ahead
 * of the frame that reports it, and startup then fails with "No Choreographer#doFrame ends
 * after reportFullyDrawn".
 */
internal fun MacrobenchmarkScope.waitForHome() {
    checkNotNull(device.wait(Until.findObject(By.desc("Transactions")), TIMEOUT_MS)) { "Home never appeared" }
    checkNotNull(device.wait(Until.findObject(LIST_ROW), TIMEOUT_MS)) { "Home's transactions never loaded" }
    device.waitForIdle()
}

/** The tab opens on This Month, so All Time is what puts every seeded row in the list. */
internal fun MacrobenchmarkScope.openTransactions() {
    device.findObject(By.desc("Transactions")).click()
    tap("This Month")
    tap("All Time")
    device.waitForIdle()
}

/** Opens a tab by its label and scrolls it if it can. */
internal fun MacrobenchmarkScope.openTab(label: String) {
    checkNotNull(device.wait(Until.findObject(By.desc(label)), TIMEOUT_MS)) { "$label tab missing" }.click()
    device.waitForIdle()
    // A tab with little in it (Plan without budgets) has nothing to scroll.
    device.wait(Until.findObject(By.scrollable(true)), TAB_SETTLE_MS)?.run {
        setGestureMarginPercentage(0.2f)
        fling(Direction.DOWN)
    }
    device.waitForIdle()
}

/**
 * Waits for All Time's rows, not just its chip: This Month's rows stay on screen while All
 * Time loads, and both start with the same newest rows. Searches for the archived row the
 * seed dates before any month, in every currency, so only All Time's rows can list it, and
 * leaves the search on it. The query is part of the row's name, so the field never matches.
 */
internal fun MacrobenchmarkScope.searchAllTimeArchive() {
    val field = checkNotNull(device.wait(Until.findObject(By.clazz("android.widget.EditText")), TIMEOUT_MS)) {
        "Search field missing"
    }
    field.text = "Archive"
    checkNotNull(device.wait(Until.findObject(By.text("Demo Archive")), TIMEOUT_MS)) { "All Time's rows never loaded" }
}

private fun MacrobenchmarkScope.tap(text: String) {
    checkNotNull(device.wait(Until.findObject(By.text(text)), TIMEOUT_MS)) { "$text never appeared" }.click()
}

internal fun MacrobenchmarkScope.scrollTransactions() {
    val list = checkNotNull(device.wait(Until.findObject(By.scrollable(true).hasDescendant(LIST_ROW)), TIMEOUT_MS)) {
        "Transaction list never appeared"
    }
    val before = list.findObjects(LIST_ROW).map { it.text }
    list.setGestureMarginPercentage(0.2f)
    repeat(4) { list.fling(Direction.DOWN) }
    device.waitForIdle()
    check(list.findObjects(LIST_ROW).map { it.text } != before) { "The list did not scroll" }
}
