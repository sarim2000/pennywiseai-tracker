// What every Kotlin Multiplatform module shares: the JDK toolchain and, on Mac
// hosts, the iOS device and Apple-silicon simulator targets. No iosX64:
// androidx.sqlite 2.7+ dropped Intel-simulator artifacts. A module adds its own
// targets (android via pennywise.kmp.library, jvm in :parser-core).
plugins {
    id("org.jetbrains.kotlin.multiplatform")
}

kotlin {
    jvmToolchain(21)

    if (org.jetbrains.kotlin.konan.target.HostManager.hostIsMac) {
        iosArm64()
        iosSimulatorArm64()
    }
}
