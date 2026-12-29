// See README.md for what belongs here and what it may depend on.
plugins {
    id("pennywise.kmp.library")
    alias(libs.plugins.dependency.analysis)
}

kotlin {
    android {
        namespace = "com.pennywiseai.core.dates"
    }

    compilerOptions {
        // expect class LocalDate / LocalDateTime with JDK typealias actuals.
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }
}

// Only the iOS side uses kotlinx-datetime; on Android the types are java.time's. The iOS
// targets exist on Mac hosts only.
kotlin.sourceSets.matching { it.name == "iosMain" }.configureEach {
    dependencies { implementation(libs.kotlinx.datetime) }
}
