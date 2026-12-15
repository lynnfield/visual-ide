package com.genovich.visualide.standalone

import com.genovich.visualide.actions.ActionLayout
import com.genovich.visualide.graph.FlowGraph
import com.genovich.visualide.graph.GraphJson
import java.io.File
import java.nio.file.Paths
import kotlin.system.exitProcess

/**
 * `visual-ide-engine <gradle project dir> [extra source root …]`: opens the project headless and
 * prints what the engine sees — each `Action` class's diagram shape, ports, T-functions and drift,
 * the compiler's errors, and the palette. A smoke test for M2; M3 puts an MCP server here.
 *
 * `visual-ide-engine --graph <gradle project dir> [extra source root …]` prints the graph JSON
 * (`docs/graph-json.md`) instead: what the standalone viewer (`viewer/`) shows.
 */
fun main(args: Array<String>) {
    val status = try {
        run(args)
        0
    } catch (t: Throwable) {
        t.printStackTrace()
        1
    }
    // The standalone IntelliJ core leaves non-daemon pool threads behind.
    exitProcess(status)
}

private fun run(arguments: Array<String>) {
    val graph = arguments.firstOrNull() == "--graph"
    val args = if (graph) arguments.drop(1) else arguments.toList()
    val projectDir = File(args.getOrNull(0) ?: error("usage: visual-ide-engine [--graph] <gradle project dir> [extra source root …]"))
    val extraSources = args.drop(1).map { Paths.get(it).toAbsolutePath() }

    StandaloneProject.openGradle(projectDir.canonicalFile, extraSources).use { project ->
        if (graph) {
            val root = projectDir.canonicalFile.toPath()
            val flowGraph = FlowGraph(
                definitions = project.definitions().map { (file, definition, bodyError) ->
                    FlowGraph.definitionOf(
                        definition,
                        file = runCatching { root.relativize(Paths.get(file.virtualFile.path)).toString() }.getOrElse { file.name },
                        error = bodyError?.let { describe(it, "").trimEnd() },
                    )
                },
                palette = FlowGraph.paletteOf(project.palette()),
            )
            println(GraphJson.write(flowGraph))
            return@use
        }
        println("== ${project.files.size} Kotlin files")
        project.files.forEach { file ->
            val errors = project.compilerErrors(file)
            println("-- ${file.name}: ${errors.size} compiler errors" + errors.joinToString("") { "\n     $it" })
        }
        project.definitions().forEach { (file, definition, bodyError) ->
            println("\n-- class ${definition.name} (${file.name})")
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
