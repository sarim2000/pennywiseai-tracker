pluginManagement {
    // Convention plugins (pennywise.android.*, pennywise.kmp.*), see docs/architecture.md.
    includeBuild("build-logic")
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        if (providers.gradleProperty("formatMavenCentralMirror").orNull == "true") {
            maven("https://maven-central.storage-download.googleapis.com/maven2/")
        } else {
            mavenCentral()
        }
    }
}

rootProject.name = "pennywiseai-tracker"
include(":app")
include(":parser-core")
include(":shared")
include(":core:designsystem")
// Kotlin Multiplatform core modules; each README.md says what belongs there.
include(":core:common")
include(":core:decimal")
include(":core:model")
include(":core:database")
include(":core:datastore")
include(":core:data")
include(":core:domain")
include(":core:backup")
include(":core:network")
include(":core:platform")
include(":core:resources")
include(":core:ui")
include(":core:navigation")
include(":feature:exchangerates")
include(":feature:learnedcategories")
include(":baselineprofile")
// iOS targets only: a Kotlin Multiplatform module with no targets is a build error,
// and other hosts can't build the iOS ones.
if (System.getProperty("os.name").startsWith("Mac")) {
    include(":iosUmbrella")
}
