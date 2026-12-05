// See README.md for what belongs here and what it may depend on.
plugins {
    id("pennywise.kmp.library")
    alias(libs.plugins.dependency.analysis)
}

kotlin {
    android {
        namespace = "com.pennywiseai.core.datastore"
    }
}
