// A Kotlin Multiplatform library with a Room database: the Room runtime, and the
// Room compiler run by KSP once per target. Schemas export to the module's
// schemas/ directory for databases with exportSchema = true.
plugins {
    id("pennywise.kmp.library")
    id("com.google.devtools.ksp")
}

val libs = the<VersionCatalogsExtension>().named("libs")

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(libs.findLibrary("androidx-room-runtime").get())
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    val roomCompiler = libs.findLibrary("androidx-room-compiler").get()
    add("kspAndroid", roomCompiler)
    if (org.jetbrains.kotlin.konan.target.HostManager.hostIsMac) {
        add("kspIosArm64", roomCompiler)
        add("kspIosSimulatorArm64", roomCompiler)
    }
}
