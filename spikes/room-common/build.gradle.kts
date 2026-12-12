// Spike S4 (docs/spikes/s4-room-common.md): does the app's Room database compile from
// commonMain for Android and the iOS simulator? Throwaway, and only in the build with
// -Ppennywise.spikes=true. The sources are not kept here: copyAppDatabase copies them out
// of :app on every build (plus the few app files they reach into), so the probe always
// runs against today's code. -Pspike.rewrite=false copies them verbatim, to list what
// breaks before the line rewrites below and the stand-ins in src/rewrite/ apply.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.multiplatform.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    id("androidx.room3") version libs.versions.roomVersion.get()
}

val rewrite = providers.gradleProperty("spike.rewrite").orNull != "false"
val appData = rootProject.file("app/src/main/java/com/pennywiseai/tracker/data")

// Line rewrites standing in for M3.1 (types) and M2 (AppDates/Decimal). Each one is a
// blocker class in the spike doc.
val rewrites: List<Pair<Regex, String>> = listOf(
    Regex("""^package (.*)$""") to "package $1\n\nimport com.pennywiseai.spike.compat.*",
    Regex("""^import java\.math\.BigDecimal$""") to "import com.pennywiseai.spike.compat.Decimal as BigDecimal",
    Regex("""java\.math\.BigDecimal""") to "com.pennywiseai.spike.compat.Decimal",
    Regex("""BigDecimal\.ZERO""") to "DecimalZero",
    Regex("""^import java\.time\.(LocalDateTime|LocalDate|DayOfWeek)$""") to "import kotlinx.datetime.$1",
    Regex("""java\.time\.LocalTime\.MAX""") to "LocalTimeMax",
    Regex("""java\.time\.(LocalDateTime|LocalDate|YearMonth)""") to "kotlinx.datetime.$1",
    Regex("""^import java\.time\.Duration$""") to "import kotlin.time.Duration",
    Regex("""^import java\.util\.UUID$""") to "",
    Regex("""java\.util\.UUID""") to "UUID",
    Regex("""System\.currentTimeMillis\(\)""") to "currentTimeMillis()",
    Regex("""^abstract class PennyWiseDatabase""") to
        "@androidx.room3.ConstructedBy(PennyWiseDatabaseConstructor::class)\nabstract class PennyWiseDatabase",
)

val copyAppDatabase = tasks.register<Sync>("copyAppDatabase") {
    into(layout.buildDirectory.dir("copied/kotlin"))
    from(appData) {
        include("database/**")
        include("ledger/TransferPairs.kt", "ledger/ManualBalanceSum.kt", "trip/Trips.kt", "model/MerchantSuggestion.kt")
        if (rewrite) {
            // Hand-written in src/rewrite/commonMain instead (see the doc for why each).
            exclude("database/converter/Converters.kt", "database/entity/EntityExtensions.kt")
        } else {
            include("webhook/WebhookModels.kt")
        }
        into("com/pennywiseai/tracker/data")
    }
    from(rootProject.file("shared/src/commonMain/kotlin/com/pennywiseai/shared/data/bootstrap")) {
        include("DefaultCategoryData.kt")
        into("com/pennywiseai/shared/data/bootstrap")
    }
    inputs.property("rewrites", rewrites.joinToString("\n") { (regex, replacement) -> "$regex -> $replacement" })
    if (rewrite) {
        val rules = rewrites
        // `@DeleteColumn.Entries(DeleteColumn(...))` -> `@DeleteColumn(...)`: the JVM-only
        // repeatable container doesn't exist in common code.
        var inEntries = false
        filter { line ->
            when {
                Regex("""^@(DeleteColumn|DeleteTable)\.Entries\($""").matches(line) -> { inEntries = true; "" }
                inEntries && line == ")" -> { inEntries = false; "" }
                inEntries -> line.removePrefix("    ").replace(Regex("""^(DeleteColumn|DeleteTable)\("""), "@$1(")
                else -> rules.fold(line) { acc, (regex, replacement) -> acc.replace(regex, replacement) }
            }
        }
    }
}

// DatabaseCallback (the first-run seeding) lives in the app's Hilt module; lift it out as is.
val extractDatabaseCallback = tasks.register("extractDatabaseCallback") {
    val module = rootProject.file("app/src/main/java/com/pennywiseai/tracker/di/DatabaseModule.kt")
    val out = layout.buildDirectory.dir("callback/kotlin")
    inputs.file(module)
    outputs.dir(out)
    doLast {
        val text = module.readText()
        val imports = Regex("""^import (androidx\.room3\.RoomDatabase|androidx\.sqlite\.(SQLiteConnection|execSQL)|com\.pennywiseai\.shared\..*|com\.pennywiseai\.tracker\.data\.database\.execSQL)$""", RegexOption.MULTILINE)
            .findAll(text).joinToString("\n") { it.value }
        val callback = text.substring(text.indexOf("/**\n * Database callback"))
        out.get().file("com/pennywiseai/tracker/di/DatabaseCallback.kt").asFile.apply {
            parentFile.mkdirs()
            writeText("package com.pennywiseai.tracker.di\n\n$imports\n\n$callback")
        }
    }
}

kotlin {
    android {
        namespace = "com.pennywiseai.spike.roomcommon"
        compileSdk = 37
        minSdk = 26
        withHostTest {}
        withDeviceTest {
            instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }
    }
    iosSimulatorArm64()

    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
        optIn.addAll("kotlin.time.ExperimentalTime", "kotlin.uuid.ExperimentalUuidApi")
    }

    sourceSets {
        commonMain {
            kotlin.srcDir(copyAppDatabase)
            if (rewrite) kotlin.srcDir("src/rewrite/commonMain/kotlin")
            kotlin.srcDir(extractDatabaseCallback)
            dependencies {
                implementation(libs.androidx.room.runtime)
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.kotlinx.datetime)
                implementation(libs.kotlinx.serialization.json)
            }
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.androidx.sqlite.bundled)
        }
        androidMain {
            if (rewrite) kotlin.srcDir("src/rewrite/androidMain/kotlin")
            dependencies { implementation(libs.androidx.sqlite.framework) }
        }
        getByName("androidHostTest").dependencies {
            runtimeOnly(libs.androidx.sqlite.bundled.jvm)
        }
        getByName("androidDeviceTest") {
            // The device-test source set doesn't see commonTest: share it by path.
            kotlin.srcDir("src/commonTest/kotlin")
            dependencies {
                implementation(kotlin("test"))
                implementation(libs.kotlinx.coroutines.test)
                implementation(libs.androidx.sqlite.bundled)
                implementation(libs.androidx.junit)
                implementation(libs.androidx.espresso.core)
            }
        }
        iosMain {
            if (rewrite) kotlin.srcDir("src/rewrite/iosMain/kotlin")
            dependencies { implementation(libs.androidx.sqlite.bundled) }
        }
    }
}

room3 {
    // A copy, so the probe can't rewrite the app's committed schemas; the doc compares
    // what KSP writes back here with app/schemas.
    schemaDirectory(layout.buildDirectory.dir("schemas").get().asFile.path)
}

// Every committed schema except the current one, which the probe must then write itself:
// build/schemas/.../<latest>.json, to diff against the app's.
val appSchemas = rootProject.file("app/schemas/com.pennywiseai.tracker.data.database.PennyWiseDatabase")
val latestSchema = appSchemas.list()!!.maxOf { it.substringBefore('.').toInt() }
val copyAppSchemas = tasks.register<Sync>("copyAppSchemas") {
    from(appSchemas) { exclude("$latestSchema.json") }
    into(layout.buildDirectory.dir("schemas/com.pennywiseai.tracker.data.database.PennyWiseDatabase"))
}

tasks.matching { it.name.startsWith("ksp") || it.name.startsWith("copyRoomSchemas") }.configureEach {
    dependsOn(copyAppSchemas)
}

// iosSimulatorArm64Test runs on a standalone (headless) boot of this simulator.
tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest>().configureEach {
    device.set(providers.gradleProperty("spike.iosDevice").orElse("iPhone 18 Pro"))
}

dependencies {
    add("kspAndroid", libs.androidx.room.compiler)
    add("kspIosSimulatorArm64", libs.androidx.room.compiler)
}
