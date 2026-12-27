package com.pennywiseai.tracker.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Ratchet on the Gradle module graph. It reads every project-to-project dependency
 * (`project(":core:ui")`, `projects.core.ui`, a test module's `targetProjectPath`)
 * in the build scripts of the modules `settings.gradle.kts` includes, plus the ones
 * a `pennywise.*` convention plugin adds to each module that applies it, and
 * compares them with `config/architecture/module-graph.txt`.
 *
 * Unlike [PackageEdgeRatchetTest] it fails on a stale entry too: the file is the
 * module graph, so it stays exact. Add or delete lines in the PR that changes a
 * build script. Feature modules never depend on each other, whatever the file
 * says. Only whole-line and block comments are skipped.
 */
class ModuleGraphRatchetTest {

    @Test
    fun `module graph matches module-graph txt`() {
        val listed = parseGraph(GRAPH.readText())
        val current = ModuleGraph.edges(ROOT)

        val added = current - listed
        val stale = listed - current
        assertTrue(
            buildString {
                if (added.isNotEmpty()) {
                    appendLine(
                        "New module dependencies. Check they point the right way (docs/architecture.md, " +
                            "\"Module Structure\" and the module READMEs), then add them to $GRAPH_PATH:",
                    )
                    added.sorted().forEach { appendLine("  $it") }
                }
                if (stale.isNotEmpty()) {
                    appendLine("Dependencies in $GRAPH_PATH that no build script declares any more. Delete them:")
                    stale.sorted().forEach { appendLine("  $it") }
                }
            },
            added.isEmpty() && stale.isEmpty(),
        )
    }

    @Test
    fun `feature modules do not depend on each other`() {
        val featureToFeature = ModuleGraph.edges(ROOT).filter { edge ->
            val (from, to) = edge.split(" -> ")
            from.startsWith(":feature:") && to.startsWith(":feature:")
        }
        assertTrue(
            "A feature module depends on another one. Move what they share to a core module " +
                "(core/ui, core/domain, …) or navigate through core/navigation:\n" +
                featureToFeature.sorted().joinToString("\n") { "  $it" },
            featureToFeature.isEmpty(),
        )
    }

    @Test
    fun `every included module is read`() {
        val modules = ModuleGraph.modules(ROOT)
        for (module in listOf(":app", ":shared", ":parser-core", ":core:decimal")) {
            assertTrue("$module is not in settings.gradle.kts any more. Did the include parsing break?", module in modules)
        }
    }

    @Test
    fun `parser reads every module of an include call`() {
        val settings = """
            include(":app")
            include(":feature:a", ":feature:b",)
            // include(":commented:out")
        """.trimIndent()
        assertEquals(setOf(":app", ":feature:a", ":feature:b"), ModuleGraph.includes(settings))
    }

    @Test
    fun `parser reads project references, accessors and convention plugins`() {
        val script = """
            plugins {
                id("pennywise.kmp.feature")
            }
            // implementation(project(":commented:out"))
            /* api(project(":block:comment")) /* nested */ */
            val excluded = "org/bouncycastle/**" // project(":trailing:comment")
            dependencies {
                implementation(project(":core:model"))
                implementation(project(path = ":core:data"))
                api(projects.core.designsystem)
                add("kspAndroid", projects.parserCore)
            }
            android { targetProjectPath = ":app" }
        """.trimIndent()
        val modules = setOf(":app", ":core:model", ":core:data", ":core:designsystem", ":parser-core", ":core:ui")
        assertEquals(
            setOf(":app", ":core:model", ":core:data", ":core:designsystem", ":parser-core"),
            ModuleGraph.references(script, modules),
        )
        assertEquals(setOf("pennywise.kmp.feature"), ModuleGraph.conventionPlugins(script))
    }

    @Test
    fun `graph parser rejects malformed lines`() {
        assertEquals(setOf(":app -> :shared"), parseGraph("# header\n\n:app  ->  :shared\n"))
        val error = runCatching { parseGraph("app -> shared\n") }.exceptionOrNull()
        assertTrue("Expected a malformed-line error, got $error", error is IllegalArgumentException)
    }

    /** One `:from -> :to` per line, `#` comments and blank lines ignored. */
    private fun parseGraph(text: String): Set<String> = text.lines()
        .map { it.substringBefore('#').trim() }
        .filter { it.isNotEmpty() }
        .map { line ->
            val parts = line.split("->").map { it.trim() }
            require(parts.size == 2 && parts.all { MODULE_PATH.matches(it) }) {
                "Malformed line in $GRAPH_PATH: '$line'. Expected ':from -> :to'."
            }
            "${parts[0]} -> ${parts[1]}"
        }
        .toSet()

    private companion object {
        const val GRAPH_PATH = "config/architecture/module-graph.txt"

        val MODULE_PATH = Regex("""(:[\w-]+)+""")

        /** Gradle runs tests from the module dir; an IDE may run them from the root. */
        val ROOT: File = (if (File("settings.gradle.kts").isFile) File(".") else File("..")).canonicalFile

        val GRAPH = File(ROOT, GRAPH_PATH)
    }
}

/** Reads the project-to-project edges out of the build scripts. */
internal object ModuleGraph {
    private val INCLUDE = Regex("""\binclude\(([^)]*)\)""")
    private val MODULE_LITERAL = Regex(""""(:[\w:-]+)"""")
    private val PROJECT_CALL = Regex("""(?:project\(\s*(?:path\s*=\s*)?|targetProjectPath\s*=\s*)"(:[\w:-]+)"""")
    private val PROJECT_ACCESSOR = Regex("""\bprojects((?:\.\w+)+)""")
    private val PLUGIN_ID = Regex("""id\(\s*"(pennywise\.[\w.-]+)"\s*\)""")

    /** Every included module path, e.g. `:core:ui`. */
    fun modules(root: File): Set<String> = includes(File(root, "settings.gradle.kts").readText())

    /** The modules of every `include(...)`, which can name several. */
    fun includes(settings: String): Set<String> = INCLUDE.findAll(settings.stripComments())
        .flatMap { call -> MODULE_LITERAL.findAll(call.groupValues[1]).map { it.groupValues[1] } }.toSet()

    /** `:from -> :to` for every module dependency, direct or added by a convention plugin. */
    fun edges(root: File): Set<String> {
        val modules = modules(root)
        val plugins = File(root, "build-logic/src/main/kotlin").listFiles { f -> f.name.endsWith(".gradle.kts") }
            .orEmpty().associate { it.name.removeSuffix(".gradle.kts") to it.readText() }
        return modules.flatMap { module ->
            val script = File(root, module.removePrefix(":").replace(':', '/') + "/build.gradle.kts")
            if (!script.isFile) return@flatMap emptyList()
            val text = script.readText()
            val viaPlugins = appliedPlugins(text, plugins).flatMap { references(plugins.getValue(it), modules) }
            (references(text, modules) + viaPlugins - module).map { "$module -> $it" }
        }.toSet()
    }

    /** The modules a script references, by path or by type-safe accessor. */
    fun references(script: String, modules: Set<String>): Set<String> {
        val code = script.stripComments()
        val byPath = PROJECT_CALL.findAll(code).map { it.groupValues[1] }
        // projects.core.designsystem -> :core:designsystem, projects.parserCore -> :parser-core.
        val byKey = modules.associateBy { it.lowercase().replace("-", "").replace(":", ".") }
        val byAccessor = PROJECT_ACCESSOR.findAll(code).mapNotNull { byKey[it.groupValues[1].lowercase()] }
        return (byPath + byAccessor).toSet()
    }

    fun conventionPlugins(script: String): Set<String> =
        PLUGIN_ID.findAll(script.stripComments()).map { it.groupValues[1] }.toSet()

    /** The convention plugins a script applies, and the ones those apply in turn. */
    private fun appliedPlugins(script: String, plugins: Map<String, String>): Set<String> {
        val seen = mutableSetOf<String>()
        var next = conventionPlugins(script)
        while (next.isNotEmpty()) {
            seen += next
            next = next.flatMap { plugins[it]?.let(::conventionPlugins).orEmpty() }.toSet() - seen
        }
        return seen.filter { it in plugins }.toSet()
    }

    /** Drops `//` and (nesting) block comments outside string literals; keeps the strings. */
    private fun String.stripComments(): String {
        val out = StringBuilder(length)
        var i = 0
        var quote: String? = null
        while (i < length) {
            when {
                quote != null && startsWith(quote, i) -> {
                    out.append(quote)
                    i += quote.length
                    quote = null
                }
                quote == "\"" && this[i] == '\\' -> {
                    out.append(this, i, minOf(i + 2, length))
                    i += 2
                }
                quote != null -> out.append(this[i++])
                startsWith("\"\"\"", i) -> {
                    quote = "\"\"\""
                    out.append(quote)
                    i += 3
                }
                this[i] == '"' -> {
                    quote = "\""
                    out.append(this[i++])
                }
                startsWith("//", i) -> while (i < length && this[i] != '\n') i++
                startsWith("/*", i) -> {
                    var depth = 0
                    do {
                        when {
                            startsWith("/*", i) -> {
                                depth++
                                i += 2
                            }
                            startsWith("*/", i) -> {
                                depth--
                                i += 2
                            }
                            else -> i++
                        }
                    } while (depth > 0 && i < length)
                    out.append(' ')
                }
                else -> out.append(this[i++])
            }
        }
        return out.toString()
    }
}
