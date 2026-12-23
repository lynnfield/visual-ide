package com.genovich.visualide.standalone

import com.genovich.visualide.actions.ActionLayout
import com.genovich.visualide.graph.FlowGraph
import com.genovich.visualide.graph.GraphJson
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.PrintStream
import java.nio.file.Paths
import kotlin.system.exitProcess

/** The engine's version, from the jar manifest (`dev` when run from classes). */
val VERSION: String = McpServer::class.java.`package`?.implementationVersion ?: "dev"

/** `check` found problems: distinct from 1, a crash, so the hook can tell them apart. */
const val EXIT_PROBLEMS = 3

/**
 * - `visual-ide-engine mcp`: the Claude plugin's MCP server on stdio ([McpServer]).
 * - `visual-ide-engine check [--focus <file>] <path>`: the edit hook's check ([Checker]) of the
 *   Gradle project at or above `path`; exits [EXIT_PROBLEMS] when it finds any.
 * - `visual-ide-engine <gradle project dir> [extra source root …]`: opens the project headless and
 *   prints what the engine sees — each `Action` class's diagram shape, ports, T-functions and drift,
 *   the compiler's errors, and the palette.
 * - `visual-ide-engine --graph <gradle project dir> [extra source root …]` prints the graph JSON
 *   (`docs/graph-json.md`) instead: what the standalone viewer (`viewer/`) shows.
 */
private val USAGE = """
    |visual-ide-engine $VERSION
    |
    |Usage:
    |  visual-ide-engine <gradle project dir> [extra source root …]          what the engine reads: each Action class's flow, ports, T-functions, compiler errors, palette
    |  visual-ide-engine --graph <gradle project dir> [extra source root …]  the same as graph JSON (visual-ide.graph v1)
    |  visual-ide-engine check [--focus <file>] <path>                       the edit hook's check; exits $EXIT_PROBLEMS when it finds problems
    |  visual-ide-engine mcp                                                 the Claude plugin's MCP server on stdio
    |  visual-ide-engine --version
""".trimMargin()

fun main(args: Array<String>) {
    val status = try {
        when (args.firstOrNull()) {
            "--version" -> println(VERSION).let { 0 }
            "--help", "-h", null -> println(USAGE).let { 0 }
            "mcp" -> mcp()
            "check" -> check(args.drop(1))
            else -> if (args[0].startsWith("-") && args[0] != "--graph") {
                System.err.println("Unknown option ${args[0]}.\n\n$USAGE")
                2
            } else {
                run(args).let { 0 }
            }
        }
    } catch (t: Throwable) {
        t.printStackTrace()
        1
    }
    // The standalone IntelliJ core leaves non-daemon pool threads behind.
    exitProcess(status)
}

private fun mcp(): Int {
    val protocol = PrintStream(FileOutputStream(FileDescriptor.out), true, Charsets.UTF_8)
    // Nothing but protocol messages may reach stdout: anything the Analysis API logs goes to stderr.
    System.setOut(System.err)
    val directory = (System.getenv("CLAUDE_PROJECT_DIR") ?: System.getProperty("user.dir")).let { Paths.get(it).toAbsolutePath() }
    val cache = ClasspathCache.default()
    McpServer(
        System.`in`.bufferedReader(Charsets.UTF_8),
        protocol,
        directory,
        openProject = { root -> StandaloneProject.open(cache.read(root)) },
        openAtRevision = { root, revision, scratch ->
            val gradle = cache.read(root)
            StandaloneProject.open(GitRevision.materialize(root, gradle, revision, scratch))
        },
    ).run()
    return 0
}

private fun check(args: List<String>): Int {
    val focusAt = args.indexOf("--focus")
    val focus = if (focusAt >= 0) Paths.get(args[focusAt + 1]).toAbsolutePath().normalize() else null
    val positional = if (focusAt >= 0) args.filterIndexed { index, _ -> index != focusAt && index != focusAt + 1 } else args
    val target = positional.firstOrNull()?.let { Paths.get(it) } ?: focus ?: error("usage: visual-ide-engine check [--focus <file>] <path>")
    val root = GradleRoot.of(target) ?: error("no Gradle project at or above $target")
    val report = StandaloneProject.open(ClasspathCache.default().read(root)).use { project ->
        Checker.check(project, root.toPath(), focus)
    }
    println(report.format())
    return if (report.blocks(focus)) EXIT_PROBLEMS else 0
}

private fun run(arguments: Array<String>) {
    val graph = arguments.firstOrNull() == "--graph"
    val args = if (graph) arguments.drop(1) else arguments.toList()
    val projectDir = File(args.getOrNull(0) ?: error("usage: visual-ide-engine [--graph] <gradle project dir> [extra source root …]"))
    val extraSources = args.drop(1).map { Paths.get(it).toAbsolutePath() }

    val gradle = GradleClasspath.read(projectDir.canonicalFile)
    StandaloneProject.open(gradle, extraSources).use { project ->
        if (graph) {
            val root = projectDir.canonicalFile.toPath()
            val definitions = project.definitions()
            val flowGraph = FlowGraph(
                definitions = definitions.map { (file, definition, bodyError, _, leaf) ->
                    FlowGraph.definitionOf(
                        definition,
                        file = runCatching { root.relativize(Paths.get(file.virtualFile.path)).toString() }.getOrElse { file.name },
                        error = if (leaf) LEAF_NOTE else bodyError?.let { describe(it, "").trimEnd() },
                    ).copy(leaf = leaf)
                },
                palette = FlowGraph.paletteOf(project.palette()),
                wiring = project.wiring(definitions) { path -> runCatching { root.relativize(path).toString() }.getOrElse { path.toString() } },
            )
            println(GraphJson.write(flowGraph))
            return@use
        }
        println("== ${project.files.size} Kotlin files")
        if (gradle.skippedModules.isNotEmpty()) {
            println("-- not read, Multiplatform modules without a JVM target: ${gradle.skippedModules.joinToString()}")
        }
        project.files.forEach { file ->
            val errors = project.compilerErrors(file)
            println("-- ${file.name}: ${errors.size} compiler errors" + errors.joinToString("") { "\n     $it" })
        }
        project.definitions().forEach { (file, definition, bodyError, _, leaf) ->
            println("\n-- class ${definition.name} (${file.name})")
            if (leaf) println("   leaf: no ports, body not parsed")
            if (bodyError != null) println("   body FAILED:\n" + describe(bodyError, "     "))
            println("   body: " + shape(definition.body))
            println("   ports: " + definition.signature().ports)
            println("   T-functions: " + definition.portDefaults.keys)
            println("   drifted: ${definition.isDrifted}")
        }
        val palette = project.palette()
        println("\n== Palette")
        palette.scopeKinds.forEach { println("   scope ${it.fqName} returns=${it.returns}") }
        palette.loopKinds.forEach { println("   loop  ${it.fqName} again=${it.again.fqName} exit=${it.exit.fqName}") }
        palette.endlessLoopKinds.forEach { println("   loop  ${it.fqName} endless") }
        palette.raceKinds.forEach { println("   race  ${it.fqName}") }
    }
}

/** Pre-order node types: enough to eyeball the shape. */
private fun shape(layout: ActionLayout?): String =
    layout?.joinToString(" > ") { it::class.simpleName.orEmpty() } ?: "∅"

/** The engine's failures are a tree (each parser's reason is a suppressed exception): flatten it. */
private fun describe(t: Throwable, indent: String, depth: Int = 0): String = buildString {
    if (depth > 8) return@buildString
    append(indent).append(t.message?.lineSequence()?.first()?.take(160)).append('\n')
    t.cause?.let { append(describe(it, "$indent  ", depth + 1)) }
    t.suppressed.forEach { append(describe(it, "$indent  ", depth + 1)) }
}
