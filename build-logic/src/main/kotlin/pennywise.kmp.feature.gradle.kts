// A Kotlin Multiplatform feature module: a Compose Multiplatform screen, its
// ViewModel and UI state, reached through a Navigation 3 key. Adds the JetBrains
// lifecycle and Navigation 3 artifacts every feature uses, and Metro for
// constructor injection. The module adds anything else it compiles against.
plugins {
    id("pennywise.kmp.compose")
    id("dev.zacsweers.metro")
}

val libs = the<VersionCatalogsExtension>().named("libs")

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(libs.findLibrary("jetbrains-lifecycle-viewmodel-compose").get())
            implementation(libs.findLibrary("jetbrains-lifecycle-runtime-compose").get())
            implementation(libs.findLibrary("jetbrains-lifecycle-viewmodel-navigation3").get())
            implementation(libs.findLibrary("jetbrains-navigation3-ui").get())
        }
    }
}
