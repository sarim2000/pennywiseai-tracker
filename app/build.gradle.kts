import java.util.Properties
import org.gradle.api.tasks.PathSensitivity

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt.android)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.pennywiseai.tracker"
    compileSdk = 37
    
    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        applicationId = "dev.autocent"
        minSdk = 26
        targetSdk = 36
        versionCode = 109
        versionName = "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        
        // Load RSA public key and OAuth secrets from local.properties
        val localPropertiesFile = rootProject.file("local.properties")
        val localProperties = Properties()
        if (localPropertiesFile.exists()) {
            localProperties.load(localPropertiesFile.inputStream())
        }

        val rsaPublicKey = localProperties.getProperty("RSA_PUBLIC_KEY", "")
        buildConfigField("String", "RSA_PUBLIC_KEY", "\"$rsaPublicKey\"")
        // Cloudflare Worker that frees a license key's activation so it
        // can move to a new phone. Empty = "Move to this device" hidden.
        val licenseMoveUrl = localProperties.getProperty("LICENSE_MOVE_URL", "")
        buildConfigField("String", "LICENSE_MOVE_URL", "\"$licenseMoveUrl\"")
        // OAuth Client ID for Google Drive Backup
        val driveClientId = localProperties.getProperty("GOOGLE_DRIVE_CLIENT_ID", "")
        buildConfigField("String", "GOOGLE_DRIVE_CLIENT_ID", "\"$driveClientId\"")

        // Upstream PennyWise base version/commit (single source of truth in scripts/upstream_sync_state.json)
        val syncStateFile = rootProject.file("scripts/upstream_sync_state.json")
        val syncStateText = if (syncStateFile.exists()) syncStateFile.readText() else ""
        val upstreamBaseCommit = Regex("\"base_commit\"\\s*:\\s*\"([0-9a-fA-F]+)\"")
            .find(syncStateText)?.groupValues?.get(1)?.take(9) ?: "unknown"
        val upstreamBaseVersion = Regex("\"upstream_version\"\\s*:\\s*\"([^\"]+)\"")
            .find(syncStateText)?.groupValues?.get(1) ?: "unknown"
        buildConfigField("String", "UPSTREAM_BASE_COMMIT", "\"$upstreamBaseCommit\"")
        buildConfigField("String", "UPSTREAM_BASE_VERSION", "\"$upstreamBaseVersion\"")
    }

    val fdroidSplitApks = providers.gradleProperty("fdroidSplitApks").orNull.toBoolean()
    val hasReleaseSigningEnv = !System.getenv("RELEASE_STORE_FILE").isNullOrBlank()

    signingConfigs {
        // Only create signing config for non-F-Droid builds, OR when CI explicitly passes env secrets
        // (keeps upstream F-Droid reproducible builds untouched).
        if (!gradle.startParameter.taskNames.any { it.contains("fdroid", ignoreCase = true) } || hasReleaseSigningEnv) {
            val localPropertiesFile = rootProject.file("local.properties")
            if (hasReleaseSigningEnv) {
                create("release") {
                    storeFile = file(System.getenv("RELEASE_STORE_FILE"))
                    storePassword = System.getenv("RELEASE_STORE_PASSWORD") ?: ""
                    keyAlias = System.getenv("RELEASE_KEY_ALIAS") ?: ""
                    keyPassword = System.getenv("RELEASE_KEY_PASSWORD") ?: ""
                }
            } else if (localPropertiesFile.exists()) {
                create("release") {
                    val localProperties = Properties()
                    localProperties.load(localPropertiesFile.inputStream())
                    
                    val keystorePath = localProperties.getProperty("RELEASE_STORE_FILE", "")
                    if (keystorePath.isNotEmpty()) {
                        storeFile = file(keystorePath)
                        storePassword = localProperties.getProperty("RELEASE_STORE_PASSWORD", "")
                        keyAlias = localProperties.getProperty("RELEASE_KEY_ALIAS", "")
                        keyPassword = localProperties.getProperty("RELEASE_KEY_PASSWORD", "")
                    }
                }
            }
        }
    }
    
    flavorDimensions += "version"
    productFlavors {
        create("fdroid") {
            dimension = "version"
            isDefault = true // <--- Add this here
            // F-Droid builds will use their own signing
            // Only restrict F-Droid to ARM architectures when not building CI split APKs for all ABIs.
            if (!fdroidSplitApks) {
                ndk {
                    abiFilters += setOf("arm64-v8a", "armeabi-v7a")
                }
            }
            // Type-safe flavor check for code that adapts to F-Droid (everything
            // unlocked, tip-jar instead of Pro). Beats matching BuildConfig.FLAVOR
            // against the "fdroid" string literal, which a typo would silently break.
            buildConfigField("boolean", "IS_FDROID_BUILD", "true")
        }
        create("standard") {
            dimension = "version"
            // isDefault = true  <--- Remove from standard
            // Standard flavor includes all architectures (including x86 for emulators)
            buildConfigField("boolean", "IS_FDROID_BUILD", "false")
        }
    }

    splits {
        abi {
            // Disable splits for F-Droid builds and bundle builds unless CI requests -PfdroidSplitApks=true.
            //noinspection WrongGradleMethod
            val runTasks = gradle.startParameter.taskNames.map { it.lowercase() }
            //noinspection WrongGradleMethod
            val isBundleBuild = runTasks.any { it.contains("bundle") }   // e.g., :app:bundleRelease
            //noinspection WrongGradleMethod
            val isFdroidBuild = runTasks.any { it.contains("fdroid") }

            isEnable = !isBundleBuild && (!isFdroidBuild || fdroidSplitApks)

            reset()
            include("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
            isUniversalApk = true
        }
    }


    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            // en-XA / ar-XB pseudo-locales: untranslated (hardcoded) text stands
            // out as plain English, and RTL layout bugs show up without a translation.
            isPseudoLocalesEnabled = true
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            
            // Use release signing if configured; fallback to debug signing so test release APKs can be sideloaded
            val releaseSigningConfig = signingConfigs.findByName("release")
            if (releaseSigningConfig != null && releaseSigningConfig.storeFile != null) {
                signingConfig = releaseSigningConfig
            } else {
                signingConfig = signingConfigs.getByName("debug")
            }
            
            // Include debug symbols for native crashes
            ndk {
                debugSymbolLevel = "SYMBOL_TABLE"
            }
        }
    }
    // Lists every values-<lang>/ folder as a supported locale, so Android 13+
    // shows PennyWise under System settings → App languages.
    androidResources {
        generateLocaleConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        jniLibs {
            keepDebugSymbols += setOf(
                "**/libandroidx.graphics.path.so",
                "**/libdatastore_shared_counter.so",
                "**/liblitertlm_jni.so",
                "**/libsqliteJni.so",
            )
        }
        resources {
            excludes += setOf(
                "META-INF/LICENSE.md",
                "META-INF/LICENSE-notice.md",
                "META-INF/NOTICE.md",
                "org/bouncycastle/x509/CertPathReviewerMessages.properties",
                "org/bouncycastle/x509/CertPathReviewerMessages_de.properties",
            )
        }
    }
    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests {
            // Allow JVM unit tests to exercise code that touches android.util.Log
            // and other Android framework stubs without Robolectric.
            isReturnDefaultValues = true
            isIncludeAndroidResources = true
        }
        @Suppress("UnstableApiUsage")
        screenshotTests.create("screenshotTest") {
            engineVersion = "0.0.1-alpha17"
            targetVariants.add("fdroidDebug")
            dependencies {
                implementation(libs.screenshot.validation.api)
                implementation(libs.androidx.ui.tooling)
            }
        }
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        // M3 Expressive (motionScheme, button shapes, LoadingIndicator, emphasized
        // type) is still @Experimental; the whole app is built on it.
        optIn.add("androidx.compose.material3.ExperimentalMaterial3ExpressiveApi")
    }
}

// Configure Room schema export
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

// Copy changelog from fastlane to generated assets for What's New dialog
val generatedAssetsDir = layout.buildDirectory.dir("generated/assets/changelog")

tasks.register<Copy>("copyChangelog") {
    val versionCode = android.defaultConfig.versionCode
    val changelogDir = rootProject.file("fastlane/metadata/android/en-US/changelogs")
    val changelogFile = file("$changelogDir/$versionCode.txt")
    val defaultFile = file("$changelogDir/default.txt")

    from(if (changelogFile.exists()) changelogFile else defaultFile)
    into(generatedAssetsDir)
    rename { "whats_new.txt" }
}

android.sourceSets["main"].assets.directories.add(generatedAssetsDir.get().asFile.path)

tasks.matching { it.name.startsWith("merge") && it.name.contains("Assets") }.configureEach {
    dependsOn("copyChangelog")
}

// Lint tasks also need to depend on copyChangelog since they analyze generated assets
tasks.matching { it.name.contains("lint") || it.name.contains("Lint") }.configureEach {
    dependsOn("copyChangelog")
}

dependencies {
    // Local modules
    implementation(project(":parser-core"))
    implementation(project(":shared"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    
    // Material Icons Extended
    implementation(libs.androidx.compose.material.icons.extended)
    
    // Splash Screen API
    implementation(libs.androidx.core.splashscreen)
    
    // Lifecycle and ViewModel
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)

    // Navigation
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    
    // Kotlin Serialization
    implementation(libs.kotlinx.serialization.json)

    // Ktor for HTTP requests
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.content.negotiation)
    implementation(libs.ktor.serialization.kotlinx.json)
    // AI access: WebSocket line to the relay (ADR 0002)
    implementation(libs.ktor.client.okhttp) // platform TLS; CIO rejects Cloudflare certs
    implementation(libs.ktor.client.websockets)
    
    // DataStore
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.documentfile)

    // Biometric Authentication
    implementation(libs.androidx.biometric)

    // Hilt
    implementation(libs.hilt.android)
    ksp(libs.hilt.android.compiler)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    
    // Room
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.sqlite.framework) // AndroidSQLiteDriver (system SQLite)
    ksp(libs.androidx.room.compiler)
    
    // WorkManager
    implementation(libs.androidx.work.runtime.ktx)
    
    // Hilt WorkManager integration
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)

    // Glance Widget
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)

    // LiteRT-LM >= 0.14 calls SendChannel.close$default as an interface static; only
    // coroutines >= 1.11.0 provides it (see the litertlm note in libs.versions.toml, #599).
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    // LiteRT-LM for on-device LLM inference
    implementation(libs.litertlm.android)
    
    // Google Play In-App Updates (only for standard flavor)
    "standardImplementation"(libs.app.update)
    
    // Google Play In-App Reviews (only for standard flavor)
    "standardImplementation"(libs.review)
    
    testImplementation(libs.mockk)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.junit)
    testImplementation(libs.androidx.room.testing)
    testImplementation("androidx.sqlite:sqlite-bundled-jvm:2.7.1")
    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(libs.androidx.work.testing)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.mockk.android)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.ui.test.junit4)
    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)
    debugImplementation(libs.leakcanary.android)
    
    // Coil for image loading
    implementation(libs.coil.compose)
    // On-device QR for split-bill UPI requests (#346): pure-Java encoder, no Play services, no network.
    implementation(libs.zxing.core)

    // Haze blur effects
    implementation(libs.haze)
    implementation(libs.haze.blur)

    // Compose Charts
    implementation(libs.compose.charts)

    // OpenCSV for CSV export
    implementation(libs.opencsv)

    // PDFBox Android for PDF statement parsing
    implementation(libs.pdfbox.android)

    // Bouncy Castle for OpenPGP / GPG symmetric encryption
    implementation(libs.bcpg.jdk15to18)

    // Zip4j for password-protected ZIP export (AES-256)
    implementation(libs.zip4j)

    // Google Play Billing — STANDARD FLAVOR ONLY. F-Droid forbids the
    // proprietary library; its build keeps Pro features unlocked via the
    // FdroidBillingGateway stub and does not need the dep.
    "standardImplementation"(libs.billing.ktx)

    // Receipt scan OCR — enabled for BOTH standard and fdroid flavors. Tesseract (Apache-2.0)
    // runs fully on-device with the English model in src/main/assets/tessdata.
    implementation(libs.tesseract4android)

    testImplementation(kotlin("test"))
}

android.sourceSets["androidTest"].assets.directories.add("$projectDir/schemas")
// androidx.test asks for concurrent-futures 1.2.0, but AGP holds test classpaths to
// the app's runtime version (1.1.0, via Glance), so no androidTest resolves without
// this. Test-only: the app stays on 1.1.0.
// ponytail: hard-coded versions, drop this once Glance moves the app to 1.2.0.
configurations.matching { "AndroidTest" in it.name }.configureEach {
    resolutionStrategy.force(
        "androidx.concurrent:concurrent-futures:1.1.0",
        "androidx.concurrent:concurrent-futures-ktx:1.1.0",
    )
}
// StringPlaceholderParityTest reads res/ straight off disk, which Gradle can't
// infer. Without this the test task stays UP-TO-DATE when only translations
// change — i.e. for exactly the pull requests it exists to check.
tasks.withType<Test>().configureEach {
    inputs.dir(layout.projectDirectory.dir("src/main/res"))
        .withPathSensitivity(PathSensitivity.RELATIVE)
        .withPropertyName("androidResourcesForParityTest")
}
