package com.pennywiseai.tracker.data.database

import androidx.room3.Room
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.pennywiseai.tracker.di.DatabaseCallback
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/** The `database` object of the exported schema for [version] (`app/schemas`). */
internal fun exportedSchema(version: Int): JsonObject {
    val dir = listOf("schemas", "app/schemas")
        .map { File(it, "com.pennywiseai.tracker.data.database.PennyWiseDatabase") }
        .first { it.isDirectory }
    return Json.parseToJsonElement(File(dir, "$version.json").readText()).jsonObject["database"]!!.jsonObject
}

/**
 * A database file built straight from the exported schema for [version], the way Room's
 * MigrationTestHelper builds one: every table and index, the setup queries that record the
 * identity hash, and `user_version`. It stands in for a file a released build left on disk.
 */
internal fun createDatabaseFromSchema(file: File, version: Int) {
    val schema = exportedSchema(version)
    BundledSQLiteDriver().open(file.absolutePath).use { connection ->
        schema["entities"]!!.jsonArray.map { it.jsonObject }.forEach { table ->
            val name = table["tableName"]!!.jsonPrimitive.content
            connection.execSQL(table["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", name))
            table["indices"]?.jsonArray?.forEach { index ->
                connection.execSQL(index.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", name))
            }
        }
        schema["setupQueries"]!!.jsonArray.forEach { connection.execSQL(it.jsonPrimitive.content) }
        connection.execSQL("PRAGMA user_version = $version")
    }
}

/**
 * [PennyWiseDatabase] on [file] the way a shared (KMP) module opens it: a path rather than a
 * Context, a constructor rather than reflection, the bundled SQLite, and the app's migrations
 * and seeding callback.
 */
internal fun openByPath(file: File): PennyWiseDatabase =
    Room.databaseBuilder(file.absolutePath) { PennyWiseDatabase_Impl() }
        .addMigrations(*PennyWiseMigrations.ALL_MIGRATIONS)
        .setDriver(BundledSQLiteDriver())
        .addCallback(DatabaseCallback())
        .build()

/** Every row of [sql], each as its columns' text (null for NULL). */
internal fun SQLiteConnection.rows(sql: String): List<List<String?>> = prepare(sql).use { s ->
    buildList { while (s.step()) add(List(s.getColumnCount()) { if (s.isNull(it)) null else s.getText(it) }) }
}
