// See README.md for what belongs here and what it may depend on.
plugins {
    id("pennywise.kmp.room")
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.dependency.analysis)
}

kotlin {
    android {
        namespace = "com.pennywiseai.core.database"
    }

    sourceSets {
        commonMain.dependencies {
            // Entities expose Decimal and the date types; DAOs expose Flow.
            api(project(":core:dates"))
            api(project(":core:decimal"))
            api(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
        }
        getByName("androidHostTest").dependencies {
            implementation(libs.junit)
            implementation(libs.mockk)
            implementation(libs.androidx.room.testing)
            // A real SQLite on the JVM; test-only, so the APK stays free of it.
            implementation(libs.androidx.sqlite.bundled.jvm)
        }
    }
}

// The iOS targets exist on Mac hosts only.
kotlin.sourceSets.matching { it.name == "iosTest" }.configureEach {
    dependencies {
        implementation(libs.androidx.sqlite.bundled)
        implementation(libs.kotlinx.coroutines.test)
    }
}

// The migration tests build old files from the exported schemas.
tasks.withType<Test>().configureEach {
    inputs.dir("schemas").withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("schemas")
}
