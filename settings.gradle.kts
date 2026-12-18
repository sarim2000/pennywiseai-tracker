pluginManagement {
    // Convention plugins (pennywise.android.*), see docs/architecture.md.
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
        // Tesseract4Android (receipt scan OCR) is published on JitPack only; nothing else
        // may be fetched from there.
        maven("https://jitpack.io") {
            content { includeGroup("cz.adaptech.tesseract4android") }
        }
    }
}

rootProject.name = "pennywiseai-tracker"
include(":app")
include(":parser-core")
include(":shared")
include(":core:designsystem")
include(":feature:exchangerates")
include(":feature:learnedcategories")
include(":baselineprofile")
// Throwaway spikes (docs/spikes/): only built with -Ppennywise.spikes=true.
if (providers.gradleProperty("pennywise.spikes").orNull == "true") {
    include(":spikes:room-common")
}
