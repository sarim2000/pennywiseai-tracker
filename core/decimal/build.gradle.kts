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
            implementation(libs.kotlinx.datetime)
            implementation(libs.kotlinx.serialization.json)
        }
    }
}

// The golden tables the common tests check every target against (written on the JVM).
val goldenDir = file("src/commonTest/golden").absolutePath
tasks.withType<Test>().configureEach {
    systemProperty("pennywise.golden.dir", goldenDir)
}
tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest>().configureEach {
    environment("SIMCTL_CHILD_GOLDEN_DIR", goldenDir)
    environment("SIMCTL_CHILD_DECIMAL_BENCH", System.getenv("DECIMAL_BENCH") ?: "0")
}
