// pennywise.kmp.library sets the targets (android, plus iosArm64 and
// iosSimulatorArm64 on Mac hosts) and pennywise.kmp.room the Room compiler per target.
plugins {
    id("pennywise.kmp.library")
    id("pennywise.kmp.room")
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.dependency.analysis)
}

kotlin {
    android {
        namespace = "com.pennywiseai.shared"
    }

    targets.withType<org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget>().configureEach {
        binaries.framework {
            baseName = "Shared"
            isStatic = true
        }
    }

    sourceSets {
        val commonMain by getting {
            dependencies {
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.kotlinx.serialization.json)
                implementation(libs.kotlinx.datetime)
                implementation(project(":parser-core"))
                implementation(project(":core:database"))
            }
        }
        val commonTest by getting {
            dependencies {
                implementation(libs.kotlinx.coroutines.test)
                // SharedDatabaseMigrationTest opens a real SQLite. Test-only, so the APK stays free of it.
                implementation(libs.androidx.sqlite.bundled)
            }
        }
        getByName("androidHostTest").dependencies {
            // The Android bundled-SQLite artifact ships device JNI only; its JVM twin (same version,
            // same classes) carries host natives, so the migration test runs a real SQLite here.
            runtimeOnly(libs.androidx.sqlite.bundled.jvm)
        }
        val androidMain by getting {
            // Bank SMS parsers are platform code in parser-core (no common API),
            // so the one bridge file compiles into each platform source set.
            kotlin.srcDir("src/bankParserMain/kotlin")
        }
        if (org.jetbrains.kotlin.konan.target.HostManager.hostIsMac) {
            iosMain {
                kotlin.srcDir("src/bankParserMain/kotlin")
                // iOS only: Android uses the app's framework driver, and in commonMain this
                // put a 1.25 MB native SQLite per ABI into every Android APK.
                dependencies { implementation(libs.androidx.sqlite.bundled) }
            }
        }
    }
}
