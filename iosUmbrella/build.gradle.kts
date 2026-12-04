// The PennyWiseKit framework, the iOS app's single entry into the KMP modules.
// iOS targets only, so settings.gradle.kts includes it on macOS only. The legacy
// app keeps linking :shared's "Shared" framework until it is retired.
plugins {
    id("pennywise.kmp.base")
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
        }
    }
}
