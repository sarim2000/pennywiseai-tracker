// A Kotlin Multiplatform feature module: a Compose Multiplatform screen, its
// ViewModel and UI state, reached through a Navigation 3 key. Adds the JetBrains
// lifecycle and Navigation 3 artifacts every feature uses, Metro for constructor
// injection and the shared components in :core:ui. The module adds
// anything else it compiles against. :core:designsystem joins once it is a
// Compose Multiplatform module; today it is Android-only.
plugins {
    id("pennywise.kmp.compose")
    id("dev.zacsweers.metro")
}

val libs = the<VersionCatalogsExtension>().named("libs")

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(project(":core:ui"))
            implementation(libs.findLibrary("jetbrains-lifecycle-viewmodel-compose").get())
            implementation(libs.findLibrary("jetbrains-lifecycle-runtime-compose").get())
            implementation(libs.findLibrary("jetbrains-lifecycle-viewmodel-navigation3").get())
            implementation(libs.findLibrary("jetbrains-navigation3-ui").get())
        }
    }
}
