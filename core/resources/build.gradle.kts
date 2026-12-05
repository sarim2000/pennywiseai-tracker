// See README.md for what belongs here and what it may depend on.
plugins {
    id("pennywise.kmp.compose")
    alias(libs.plugins.dependency.analysis)
}

kotlin {
    android {
        namespace = "com.pennywiseai.core.resources"
    }

    sourceSets {
        commonMain.dependencies {
            api(libs.compose.multiplatform.components.resources)
        }
    }
}

// Every module reads strings and drawables through this module's Res class.
compose.resources {
    publicResClass = true
    packageOfResClass = "com.pennywiseai.core.resources"
}
