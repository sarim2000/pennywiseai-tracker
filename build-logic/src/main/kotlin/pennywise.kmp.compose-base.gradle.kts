// Compose Multiplatform for a Kotlin Multiplatform module whose targets are set
// elsewhere: the Compose runtime, the Material 3 Expressive opt-in and :app's
// stability config. pennywise.kmp.compose adds it to Android + iOS libraries;
// :iosUmbrella applies it on its iOS-only targets.
plugins {
    id("pennywise.kmp.base")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}

val libs = the<VersionCatalogsExtension>().named("libs")

kotlin {
    compilerOptions {
        // PennyWiseTheme builds on MaterialExpressiveTheme and MotionScheme.expressive().
        optIn.add("androidx.compose.material3.ExperimentalMaterial3ExpressiveApi")
    }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.findLibrary("compose-multiplatform-runtime").get())
        }
    }
}

// Same stability config as :app, so BigDecimal / java.time fields don't make a
// module's composables unstable. Its JVM-only class names are ignored on iOS.
composeCompiler {
    stabilityConfigurationFiles.add(rootProject.layout.projectDirectory.file("compose_compiler_config.conf"))
}
