// A Kotlin Multiplatform library for Android and iOS: the SDK and JVM settings it
// shares with :app, Android host tests and kotlin-test in commonTest. The module
// sets its namespace in kotlin { android { namespace = "…" } } and declares its
// own dependencies.
plugins {
    id("pennywise.kmp.base")
    id("com.android.kotlin.multiplatform.library")
}

kotlin {
    android {
        // 37.1: Compose Multiplatform 1.13 needs it (docs/kmp-dependency-matrix.md).
        compileSdk {
            version = release(37) { minorApiLevel = 1 }
        }
        minSdk = 26
        withHostTest {}
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    sourceSets {
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}
