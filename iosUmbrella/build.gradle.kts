// The PennyWiseKit framework, the iOS app's single entry into the KMP modules.
// iOS targets only, so settings.gradle.kts includes it on macOS only. The legacy
// app keeps linking :shared's "Shared" framework until it is retired.
//
// It is also the iOS composition root, so it renders Compose Multiplatform UI
// (pennywise.kmp.compose-base: Compose without the Android target).
plugins {
    id("pennywise.kmp.compose-base")
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    targets.withType<org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget>().configureEach {
        binaries.framework {
            baseName = "PennyWiseKit"
            isStatic = true
            // Swift sees only what is exported here; keep it small (README.md).
            export(project(":core:common"))
        }
    }

    sourceSets {
        commonMain.dependencies {
            api(project(":core:common"))
            implementation(libs.compose.multiplatform.foundation)
            implementation(libs.compose.multiplatform.ui)
            implementation(libs.compose.multiplatform.material3)
            implementation(libs.compose.multiplatform.components.resources)
            implementation(libs.jetbrains.navigation3.ui)
            implementation(libs.jetbrains.lifecycle.runtime.compose)
            implementation(libs.jetbrains.savedstate)
            implementation(libs.jetbrains.savedstate.compose)
            implementation(libs.jetbrains.navigationevent.compose)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.haze)
            implementation(libs.haze.blur)
        }
    }
}

compose.resources {
    packageOfResClass = "com.pennywiseai.ios.resources"
}
