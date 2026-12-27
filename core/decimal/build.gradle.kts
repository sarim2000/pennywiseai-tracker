// See README.md for what belongs here and what it may depend on.
plugins {
    id("pennywise.kmp.library")
    alias(libs.plugins.dependency.analysis)
}

kotlin {
    android {
        namespace = "com.pennywiseai.core.decimal"
    }

    compilerOptions {
        // expect class Decimal / enum RoundingMode with JDK typealias actuals.
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    sourceSets {
        commonTest.dependencies {
            // The stored-format tables hold amounts and dates; nothing in main uses it.
            implementation(project(":core:dates"))
            implementation(libs.kotlinx.serialization.json)
        }
    }
}

// The golden tables the common tests check every target against (written on the JVM).
val goldenDir = file("src/commonTest/golden").absolutePath
// GOLDEN_REGEN and DECIMAL_BENCH change what the JVM tests do, so they are task inputs: a run
// with either set isn't skipped as up to date after a run without.
val goldenRegen = providers.environmentVariable("GOLDEN_REGEN").orElse("")
val decimalBench = providers.environmentVariable("DECIMAL_BENCH").orElse("")
tasks.withType<Test>().configureEach {
    inputs.dir(goldenDir).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("goldenTables")
    systemProperty("pennywise.golden.dir", goldenDir)
    inputs.property("goldenRegen", goldenRegen)
    inputs.property("decimalBench", decimalBench)
}
tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest>().configureEach {
    inputs.dir(goldenDir).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("goldenTables")
    environment("SIMCTL_CHILD_GOLDEN_DIR", goldenDir)
    environment("SIMCTL_CHILD_DECIMAL_BENCH", System.getenv("DECIMAL_BENCH") ?: "0")
}
