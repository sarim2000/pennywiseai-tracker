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
}
