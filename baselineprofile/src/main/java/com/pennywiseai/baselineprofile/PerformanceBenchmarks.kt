package com.pennywiseai.baselineprofile

import android.os.Trace
import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MemoryUsageMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.TraceSectionMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Library-only versus library plus ours is two APKs, not two modes: see docs/performance.md.
 * Require installs every rule in the APK's baseline.prof. Disable installs none, not even
 * the libraries', and needs warmup iterations (its constructor throws without them), so it
 * shows what a JIT-only install reaches after use.
 */
@OptIn(ExperimentalMetricApi::class)
@RunWith(AndroidJUnit4::class)
class PerformanceBenchmarks {
    @get:Rule val rule = MacrobenchmarkRule()

    private val iterations = InstrumentationRegistry.getArguments().getString("pennywise.benchmark.iterations")
        ?.toInt()?.also { require(it > 0) } ?: 10

    @Before fun seed() = seedApp()

    @Test fun startupProfile() = startup(CompilationMode.Partial(BaselineProfileMode.Require))

    @Test fun startupWarmupOnly() = startup(WARMUP_ONLY)

    @Test fun scrollProfile() = scroll(CompilationMode.Partial(BaselineProfileMode.Require))

    @Test fun scrollWarmupOnly() = scroll(WARMUP_ONLY)

    @Test fun searchProfile() = rule.measureRepeated(
        packageName = PACKAGE,
        metrics = listOf(TraceSectionMetric(SEARCH_TRACE, mode = TraceSectionMetric.Mode.First, targetPackageOnly = false)),
        compilationMode = CompilationMode.Partial(BaselineProfileMode.Require),
        iterations = iterations,
        setupBlock = {
            killProcess()
            pressHome()
            startActivityAndWait()
            waitForHome()
            openTransactions()
            check(device.wait(Until.hasObject(By.text("Demo Payroll")), SEARCH_TIMEOUT_MS)) { "Seeded rows never appeared" }
        },
    ) {
        val field = checkNotNull(device.findObject(By.clazz("android.widget.EditText"))) { "Search field missing" }
        Trace.beginSection(SEARCH_TRACE)
        try {
            field.text = "999999"
            check(device.wait(Until.hasObject(By.text("No results for \"999999\"")), SEARCH_TIMEOUT_MS)) {
                "Search never returned the empty result"
            }
        } finally {
            Trace.endSection()
        }
    }

    private fun startup(mode: CompilationMode) = rule.measureRepeated(
        packageName = PACKAGE,
        // Memory as Home settles: what the app costs just for being open.
        metrics = listOf(StartupTimingMetric(), MemoryUsageMetric(MemoryUsageMetric.Mode.Last)),
        compilationMode = mode,
        startupMode = StartupMode.COLD,
        iterations = iterations,
        setupBlock = { pressHome() },
    ) {
        startActivityAndWait()
        waitForHome()
    }

    private fun scroll(mode: CompilationMode) = rule.measureRepeated(
        packageName = PACKAGE,
        // Peak memory while every seeded row passes through the list.
        metrics = listOf(FrameTimingMetric(), MemoryUsageMetric(MemoryUsageMetric.Mode.Max)),
        compilationMode = mode,
        iterations = iterations,
        // No startupMode: COLD would kill the app after this block, undoing the navigation.
        setupBlock = {
            killProcess()
            pressHome()
            startActivityAndWait()
            waitForHome()
            openTransactions()
        },
    ) {
        scrollTransactions()
    }

    private companion object {
        const val SEARCH_TRACE = "ledgerSearch"
        const val SEARCH_TIMEOUT_MS = 30_000L
        val WARMUP_ONLY = CompilationMode.Partial(BaselineProfileMode.Disable, warmupIterations = 3)
    }
}
