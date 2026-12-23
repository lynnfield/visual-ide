package com.genovich.visualide.standalone

import com.genovich.visualide.actions.Show
import com.genovich.visualide.graph.FlowDiff
import com.genovich.visualide.graph.FlowGraph
import com.genovich.visualide.graph.GraphJson
import com.genovich.visualide.run.Recording
import com.genovich.visualide.run.Replay
import com.genovich.visualide.run.RunTrace
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.BufferedReader
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * The plugin's local MCP server (M3): JSON-RPC 2.0 over stdio, one message per line, tools only.
 * Every call opens a fresh analysis session on the project, so it always sees the files as they are
 * now (a session snapshots them when it opens); the Gradle classpath, the slow part, comes from
 * [ClasspathCache]. Calls are handled one at a time on the calling thread.
 *
 * [output] must be the real stdout: [run] is called after `System.out` was pointed at stderr, so
 * nothing the Analysis API prints can corrupt the protocol stream.
 */
class McpServer(
    private val input: BufferedReader,
    private val output: PrintStream,
    private val defaultDirectory: Path,
    /** Opens the Gradle project rooted at a directory; per call, so it sees the files as they are. */
    private val openProject: (File) -> StandaloneProject = { root -> StandaloneProject.open(ClasspathCache.default().read(root)) },
    /** Opens the project rooted at a directory as it was at a git revision, its sources copied into the given scratch directory. */
    private val openAtRevision: (File, String, Path) -> StandaloneProject = { root, revision, scratch ->
        val gradle = ClasspathCache.default().read(root)
        StandaloneProject.open(GitRevision.materialize(root, gradle, revision, scratch))
    },
) {
    private val json = Json { prettyPrint = false }

    fun run() {
        while (true) {
            val line = input.readLine() ?: return
            if (line.isBlank()) continue
            val message = runCatching { json.parseToJsonElement(line).jsonObject }.getOrElse {
                send(error(JsonNull, -32700, "parse error: ${it.message}"))
                continue
            }
            handle(message)?.let(::send)
        }
    }

    private fun send(message: JsonObject) {
        output.println(json.encodeToString(JsonObject.serializer(), message))
        output.flush()
    }

    internal fun handle(message: JsonObject): JsonObject? {
        val id = message["id"]
        val method = message["method"]?.jsonPrimitive?.contentOrNull
        if (id == null) return null // a notification (initialized, cancelled): nothing to answer
        val params = message["params"] as? JsonObject ?: JsonObject(emptyMap())
        return when (method) {
            "initialize" -> result(id, buildJsonObject {
                hostDrawsApps = supportsApps(params)
                val requested = params["protocolVersion"]?.jsonPrimitive?.contentOrNull
                put("protocolVersion", requested?.takeIf { it in SUPPORTED_PROTOCOLS } ?: SUPPORTED_PROTOCOLS.first())
                putJsonObject("capabilities") {
                    putJsonObject("tools") { put("listChanged", false) }
                    // The flow viewer, as an MCP App (`show_flow` links to it).
                    putJsonObject("resources") { put("listChanged", false) }
                    putJsonObject("extensions") { putJsonObject(MCP_APPS_EXTENSION) { putJsonArray("mimeTypes") { add(JsonPrimitive(MCP_APP_MIME_TYPE)) } } }
                }
                putJsonObject("serverInfo") {
                    put("name", "visual-ide")
                    put("version", VERSION)
                }
                put("instructions", INSTRUCTIONS)
            })

            "ping" -> result(id, JsonObject(emptyMap()))
            "tools/list" -> result(id, buildJsonObject { put("tools", JsonArray(tools.map { it.descriptor() })) })
            "resources/list" -> result(id, buildJsonObject {
                putJsonArray("resources") {
                    add(buildJsonObject {
                        put("uri", FLOW_VIEW_URI)
                        put("name", "flow")
                        put("title", "Visual IDE flow")
                        put("description", "The flow viewer: draws the graph a show_flow result carries.")
                        put("mimeType", MCP_APP_MIME_TYPE)
                    })
                }
            })
            "resources/templates/list" -> result(id, buildJsonObject { putJsonArray("resourceTemplates") {} })
            "resources/read" -> {
                val uri = params["uri"]?.jsonPrimitive?.contentOrNull
                if (uri != FLOW_VIEW_URI) return error(id, -32002, "resource not found: $uri")
                result(id, buildJsonObject {
                    putJsonArray("contents") {
                        add(buildJsonObject {
                            put("uri", FLOW_VIEW_URI)
                            put("mimeType", MCP_APP_MIME_TYPE)
                            put("text", Viewer.page())
                            // No network at all: the page is self-contained.
                            putJsonObject("_meta") { putJsonObject("ui") { put("prefersBorder", true) } }
                        })
                    }
                })
            }
            "tools/call" -> {
                val name = params["name"]?.jsonPrimitive?.contentOrNull
                val tool = tools.firstOrNull { it.name == name }
                    ?: return error(id, -32602, "unknown tool: $name")
                val arguments = params["arguments"] as? JsonObject ?: JsonObject(emptyMap())
                result(id, runCatching { tool.call(arguments) }.getOrElse { failure ->
                    toolResult(describeFailure(failure), isError = true)
                })
            }

            else -> error(id, -32601, "method not found: $method")
        }
    }

    // ---- Tools ----

    private class Tool(
        val name: String,
        val description: String,
        val properties: JsonObject,
        val required: List<String> = emptyList(),
        /** An MCP App (`ui://…`) that renders this tool's results, when it has one. */
        val uiResource: String? = null,
        val call: (JsonObject) -> JsonObject,
    ) {
        fun descriptor() = buildJsonObject {
            put("name", name)
            put("description", description)
            uiResource?.let { uri ->
                putJsonObject("_meta") {
                    putJsonObject("ui") { put("resourceUri", uri) }
                    put("ui/resourceUri", uri) // the older key, for hosts that only read that
                }
            }
            putJsonObject("inputSchema") {
                put("type", "object")
                put("properties", properties)
                if (required.isNotEmpty()) putJsonArray("required") { required.forEach { add(JsonPrimitive(it)) } }
            }
        }
    }

    private val pathProperty = "path" to buildJsonObject {
        put("type", "string")
        put("description", "A file or directory inside the Gradle project (absolute, or relative to the session's project directory). Defaults to the project directory.")
    }

    private val tools = listOf(
        Tool(
            name = "check",
            description = "Check the functions-based code of a Gradle project: compiler errors in every file that uses com.genovich.components, and every Action class whose invoke body doesn't match the shape the diagram engine reads, each with file:line:column and a hint. Run it after editing an Action class; the edit hook runs the same check.",
            properties = props(pathProperty),
        ) { arguments ->
            withProject(arguments) { root, project ->
                val report = Checker.check(project, root, focus = pathArgument(arguments))
                toolResult(report.format(), isError = false, structured = buildJsonObject {
                    put("ok", report.ok)
                    putJsonArray("problems") {
                        report.problems.forEach { problem ->
                            add(buildJsonObject {
                                put("file", root.relativizeOrSelf(problem.path))
                                put("line", problem.line)
                                put("column", problem.column)
                                put("kind", problem.kind.name.lowercase())
                                put("message", problem.message)
                                if (problem.details.isNotEmpty()) putJsonArray("details") { problem.details.forEach { add(JsonPrimitive(it)) } }
                            })
                        }
                    }
                })
            }
        },
        Tool(
            name = "parse",
            description = "Show what the diagram engine reads from each Action class: its ports (dependencies) with their Action<In, Out> types (as the class declares them, inferred where it leaves them open), which ports are T-functions (UI boundaries, from <Name>Assembly.kt), drift, and the body as a node outline (StateLoop, Passing, Action, Branch, ...). Use it to confirm a class reads the way you meant.",
            properties = props(pathProperty, "class" to stringProperty("Only this Action class (its simple or fully qualified name).")),
        ) { arguments ->
            withProject(arguments) { root, project ->
                val only = arguments.string("class")?.let(::simpleClassName)
                val summaries = Checker.check(project, root).definitions.filter { only == null || it.name == only }
                if (summaries.isEmpty()) return@withProject toolResult("No Action class${only?.let { " named $it" } ?: ""} found under $root.", isError = only != null)
                toolResult(summaries.joinToString("\n\n") { summary ->
                    buildString {
                        append("class ${summary.name} (${root.relativizeOrSelf(summary.path)}:${summary.line})")
                        append(if (summary.leaf) "  leaf: no ports, plain Kotlin over a platform object" else if (summary.parsed) "" else "  DOES NOT PARSE: run `check` for where and why")
                        if (summary.drifted) append("\n  drifted: edited since generated (its @Diagram checksum no longer matches)")
                        summary.ports.forEach { (port, types) ->
                            append("\n  port ${port}: Action<${types.first}, ${types.second}>")
                            if (port in summary.tFunctions) append("  [T-function]")
                        }
                        summary.outline?.let { append("\n  body:\n").append(it.prependIndent("    ")) }
                    }
                }, isError = false)
            }
        },
        Tool(
            name = "palette",
            description = "List the node kinds the project's libraries offer, inferred from their signatures (e.g. com.genovich.components.whileActive, updateLoopUntil): what an Action body may use besides run { }, a.to(b), when and port calls.",
            properties = props(pathProperty),
        ) { arguments ->
            withProject(arguments) { _, project ->
                val palette = project.palette()
                val lines = palette.scopeKinds.map { "scope ${it.fqName} { … }: ${if (it.returns == com.genovich.visualide.actions.ScopeKind.Returns.BlockResult) "returns the block's result" else "never returns (loops until cancelled)"}" } +
                    palette.loopKinds.map { "loop  ${it.fqName}(initial) { state -> … }: end each step with ${it.again.fqName}(nextState) to loop again or ${it.exit.fqName}(result) to exit" } +
                    palette.endlessLoopKinds.map { "loop  ${it.fqName}(initial) { state -> … }: never returns; each step's result is the next state" } +
                    palette.raceKinds.map { "race  ${it.fqName}(input, { … }, { … }, …): runs every branch on the input, the first to finish wins" }
                toolResult(lines.ifEmpty { listOf("No library node kinds on this project's classpath.") }.joinToString("\n"), isError = false)
            }
        },
        Tool(
            name = "generate",
            description = "Generate the canonical code for an Action class from its parsed body: the class itself (fully qualified, structural type parameters), its <Name>Assembly function (wiring; T-function ports default to Show(uiStateFlow.<port>Flow)) and its <Name>UiStateFlow projection. With write=true, writes <Name>Assembly.kt and <Name>UiStateFlow.kt next to the class (never the class file itself). Types are structural (Input, T1..Tn) until real port types land, so the assembly matches classes declared with type parameters in that form.",
            properties = props(
                pathProperty,
                "class" to stringProperty("The Action class (its simple or fully qualified name)."),
                "t_functions" to buildJsonObject {
                    put("type", "array")
                    putJsonObject("items") { put("type", "string") }
                    put("description", "Port names that are T-functions (UI boundaries). Defaults to the ones the existing <Name>Assembly.kt marks.")
                },
                "write" to buildJsonObject {
                    put("type", "boolean")
                    put("description", "Write <Name>Assembly.kt and <Name>UiStateFlow.kt next to the class. Default false.")
                },
            ),
            required = listOf("class"),
        ) { arguments ->
            withProject(arguments) { _, project ->
                val name = simpleClassName(arguments.string("class")!!)
                val found = project.definitions().firstOrNull { it.definition.name == name }
                    ?: return@withProject toolResult("No Action class named $name.", isError = true)
                if (found.leaf) {
                    return@withProject toolResult("$name is a leaf (no ports): there is no flow to work with.", isError = true)
                }
                if (found.bodyError != null || found.definition.body == null) {
                    return@withProject toolResult("$name's invoke body doesn't parse; run `check` and fix it first.", isError = true)
                }
                nonActionPorts(found).takeIf { arguments.boolean("write") == true }?.let { return@withProject toolResult(it, isError = true) }
                val tFunctions = (arguments["t_functions"] as? JsonArray)?.map { it.jsonPrimitive.content }
                val ports = found.definition.signature().ports.keys
                tFunctions?.filterNot { it in ports }?.takeIf { it.isNotEmpty() }?.let {
                    return@withProject toolResult("Not ports of $name: ${it.joinToString()}. Ports: ${ports.joinToString()}.", isError = true)
                }
                val definition = tFunctions?.let { names -> found.definition.copy(portDefaults = names.associateWith { Show }) } ?: found.definition
                val packageName = found.file.packageFqName.asString()
                val header = if (packageName.isEmpty()) "" else "package $packageName\n\n"
                val files = buildMap {
                    put("$name.kt", header + definition.generate().withFinalNewline())
                    put("$name${com.genovich.visualide.actions.ActionDefinition.ASSEMBLY_SUFFIX}.kt", header + definition.generateAssembly().withFinalNewline())
                    definition.generateUiStateFlow()?.let { put("$name${com.genovich.visualide.actions.ActionDefinition.UI_STATE_FLOW_SUFFIX}.kt", header + it.withFinalNewline()) }
                }
                val written = if (arguments.boolean("write") == true) {
                    val directory = File(found.file.virtualFilePath).parentFile
                    files.filterKeys { it != "$name.kt" }.map { (fileName, code) -> File(directory, fileName).apply { writeText(code) }.path }
                } else {
                    emptyList()
                }
                toolResult(buildString {
                    if (written.isNotEmpty()) append("Wrote:\n").append(written.joinToString("\n") { "  $it" }).append("\n\n")
                    files.forEach { (fileName, code) -> append("// ---- $fileName\n").append(code).append('\n') }
                }.trimEnd(), isError = false)
            }
        },
        Tool(
            name = "graph",
            description = "The project's flow graph as visual-ide.graph v1 JSON (docs/graph-json.md): every Action class as a compound graph of nodes and flow/value edges, ports and T-functions marked, plus the palette.",
            properties = props(pathProperty),
        ) { arguments ->
            withProject(arguments) { root, project -> toolResult(GraphJson.write(flowGraphOf(root, project)), isError = false) }
        },
        Tool(
            name = "show_flow",
            description = "Draw the project's Action classes as a flow diagram for the user to review: each step with what goes in and comes out, and the T-functions (where the program waits on the UI or the outside world) marked. In hosts that support MCP Apps the diagram appears in the conversation; it is also written as a self-contained HTML file (no network) to <project>/build/visual-ide/flow.html, whose path is returned for hosts that don't.",
            properties = props(pathProperty),
            uiResource = FLOW_VIEW_URI,
        ) { arguments ->
            withProject(arguments) { root, project ->
                val graph = flowGraphOf(root, project)
                val file = root.resolve("build/visual-ide/flow.html").toFile()
                file.parentFile.mkdirs()
                file.writeText(Viewer.embed(graph))
                toolResult(
                    "Wrote ${file.path} (${graph.definitions.size} Action ${if (graph.definitions.size == 1) "class" else "classes"}: ${graph.definitions.joinToString { it.name }}). ${openIt(file)}",
                    isError = false,
                    // What the MCP App draws: the viewer reads the graph from structuredContent.
                    structured = drawable { GraphJson.write(graph) },
                )
            }
        },
        Tool(
            name = "flow_diff",
            description = "Show what a change does to the logic: compares the flow graph of the project's Action classes now (the working tree) with the same project at a git revision (default HEAD), and lists the definitions, ports (types, T-functions) and steps added, removed or changed. Steps are matched by content, so an inserted step is one change. In hosts that support MCP Apps the new flow is drawn with the changes marked; it is also written to <project>/build/visual-ide/diff.html. Use it to review a change before committing, or against a branch's base (e.g. `main`).",
            properties = props(
                pathProperty,
                "base" to stringProperty("The git revision to compare with: a commit, branch or tag (default HEAD, the last commit)."),
            ),
            uiResource = FLOW_VIEW_URI,
        ) { arguments ->
            val base = arguments.string("base")?.takeIf { it.isNotBlank() } ?: "HEAD"
            withProject(arguments) { root, project ->
                val now = flowGraphOf(root, project)
                val scratch = Files.createTempDirectory("visual-ide-base")
                try {
                    val before = try {
                        openAtRevision(root.toFile(), base, scratch).use { flowGraphOf(scratch, it) }
                    } catch (unavailable: GitRevision.NotAvailable) {
                        return@withProject toolResult(unavailable.message.orEmpty(), isError = true)
                    }
                    val diff = FlowDiff.of(before, now)
                    val marked = diff.annotate(now)
                    val file = root.resolve("build/visual-ide/diff.html").toFile()
                    file.parentFile.mkdirs()
                    file.writeText(Viewer.embed(marked))
                    toolResult(
                        diff.format(base).trimEnd() + "\n\nThe changes drawn on the flow: ${openIt(file)}",
                        isError = false,
                        structured = drawable { GraphJson.write(marked) },
                    )
                } finally {
                    scratch.toFile().deleteRecursively()
                }
            }
        },
        Tool(
            name = "record",
            description = "Set up recording of an Action class's runs (M5): writes two generated files into the project's tests, in the class's package: RunJournal.kt (logs every call of a wrapped Action and writes a visual-ide.journal JSON file; no library needed) and <Name>Recording.kt (<Name>Assembly with the same parameters, every port and the run recorded; a class with no <Name>Assembly.kt is built through its own constructor, every port a parameter). In a test, build the class with <Name>Recording(journal = RunJournal(\"pkg.Name\"), ...) instead of <Name>Assembly(...), run it, then journal.writeTo(File(\"build/visual-ide/journals/<run>.journal.json\")). Read the journal back with trace_run.",
            properties = props(
                pathProperty,
                "class" to stringProperty("The Action class (its simple or fully qualified name)."),
                "test_dir" to stringProperty("The test source directory to write into (its package folders are added). Defaults to the class's source root with src/main/ replaced by src/test/, or the module's JVM test folder (src/jvmTest/kotlin) in Kotlin Multiplatform."),
            ),
            required = listOf("class"),
        ) { arguments ->
            withProject(arguments) { root, project ->
                val name = simpleClassName(arguments.string("class")!!)
                val found = project.definitions().firstOrNull { it.definition.name == name }
                    ?: return@withProject toolResult("No Action class named $name.", isError = true)
                if (found.leaf) {
                    return@withProject toolResult("$name is a leaf (no ports): there is no flow to work with.", isError = true)
                }
                if (found.bodyError != null || found.definition.body == null) {
                    return@withProject toolResult("$name's invoke body doesn't parse; run `check` and fix it first.", isError = true)
                }
                nonActionPorts(found)?.let { return@withProject toolResult(it, isError = true) }
                // A class wired by hand (no <Name>Assembly) is recorded through its own constructor.
                val constructor = !hasAssembly(found)
                val packageName = found.file.packageFqName.asString()
                val testDir = testDirOf(root, found, project.testRoots, arguments.string("test_dir"))
                    ?: return@withProject toolResult("$name isn't under src/main/; pass test_dir.", isError = true)
                val header = if (packageName.isEmpty()) "" else "package $packageName\n\n"
                testDir.mkdirs()
                val written = listOf(
                    File(testDir, "${Recording.JOURNAL_CLASS}.kt").apply { writeText(header + Recording.journalSource()) },
                    File(testDir, "$name${Recording.SUFFIX}.kt").apply { writeText(header + Recording.generate(found.definition, packageName, constructor)) },
                )
                val qualifiedName = if (packageName.isEmpty()) name else "$packageName.$name"
                toolResult(buildString {
                    append("Wrote:\n").append(written.joinToString("\n") { "  ${root.relativizeOrSelf(it.toPath())}" })
                    append("\n\nIn a test:\n")
                    append("  val journal = ${Recording.JOURNAL_CLASS}(\"$qualifiedName\")\n")
                    append("  val action = $name${Recording.SUFFIX}(journal = journal, /* ${if (constructor) "every port of $name" else "the same arguments as $name${com.genovich.visualide.actions.ActionDefinition.ASSEMBLY_SUFFIX}"} */)\n")
                    append("  try { action(input) } finally { journal.writeTo(java.io.File(\"build/visual-ide/journals/<run>.journal.json\")) }\n")
                    append("Then trace_run with that journal.")
                }, isError = false)
            }
        },
        Tool(
            name = "trace_run",
            description = "Place a recorded run (a visual-ide.journal JSON file: every port call of one run, in order) on its Action class's flow: which node made each call, the values at each T-function, and whether the run finished, stopped while waiting at a T-function, or diverged from the flow as the code is now (the first call the code would make differently). Use it to explain what a recorded run did, or to see where a change breaks an old recording. In hosts that support MCP Apps the flow is drawn with the run on it (the path taken, how often each step ran, the values at each T-function, the divergence); it is also written to <project>/build/visual-ide/run.html.",
            properties = props(
                pathProperty,
                "journal" to stringProperty("The journal file (absolute, or relative to the session's project directory)."),
            ),
            required = listOf("journal"),
            uiResource = FLOW_VIEW_URI,
        ) { arguments ->
            val journalPath = defaultDirectory.resolve(arguments.string("journal")!!).toAbsolutePath().normalize()
            val journal = try {
                JournalJson.read(journalPath.toFile().readText())
            } catch (missing: java.io.IOException) {
                return@Tool toolResult("Can't read the journal $journalPath: ${missing.message}", isError = true)
            } catch (invalid: JournalJson.Invalid) {
                return@Tool toolResult("$journalPath: ${invalid.message}", isError = true)
            }
            withProject(arguments) { root, project ->
                val simpleName = journal.definition.substringAfterLast('.')
                val definition = flowGraphOf(root, project).definitions.firstOrNull { it.name == simpleName }
                    ?: return@withProject toolResult("No Action class named $simpleName (the journal's ${journal.definition}) under $root.", isError = true)
                val trace = RunTrace.of(definition, journal)
                // The run view: the whole graph, this definition carrying the trace, first.
                val graph = flowGraphOf(root, project).let { full ->
                    full.copy(definitions = listOf(definition.copy(run = trace)) + full.definitions.filter { it.name != simpleName })
                }
                val file = root.resolve("build/visual-ide/run.html").toFile()
                file.parentFile.mkdirs()
                file.writeText(Viewer.embed(graph))
                toolResult(
                    trace.format() + "\n\nThe run drawn on the flow: ${openIt(file)}",
                    isError = false,
                    structured = drawable { GraphJson.write(graph) },
                )
            }
        },
        Tool(
            name = "replay",
            description = "Turn a recorded run (a visual-ide.journal file) into a regression test (M5): writes <Name><Run>ReplayTest.kt into the project's tests, next to RunJournal.kt, which it (re)writes too. The test builds the class through <Name>Assembly (or its constructor when there is none) with every port answering from the recording, and fails at the first call the code makes differently (another port, another input, a missing or extra call), naming it. Use it to pin down a bug's run before fixing it, or to keep a good run as a test. Also reports whether the code as it is now still makes the run (trace_run's verdict).",
            properties = props(
                pathProperty,
                "journal" to stringProperty("The journal file (absolute, or relative to the session's project directory)."),
                "name" to stringProperty("The run's name in the test class (<Name><Run>ReplayTest). Defaults to the journal's file name: win.journal.json gives Win."),
                "test_dir" to stringProperty("The test source directory to write into (its package folders are added). Defaults to the class's source root with src/main/ replaced by src/test/, or the module's JVM test folder (src/jvmTest/kotlin) in Kotlin Multiplatform."),
            ),
            required = listOf("journal"),
        ) { arguments ->
            val journalPath = defaultDirectory.resolve(arguments.string("journal")!!).toAbsolutePath().normalize()
            val journal = try {
                JournalJson.read(journalPath.toFile().readText())
            } catch (missing: java.io.IOException) {
                return@Tool toolResult("Can't read the journal $journalPath: ${missing.message}", isError = true)
            } catch (invalid: JournalJson.Invalid) {
                return@Tool toolResult("$journalPath: ${invalid.message}", isError = true)
            }
            withProject(arguments) { root, project ->
                val name = journal.definition.substringAfterLast('.')
                val found = project.definitions().firstOrNull { it.definition.name == name }
                    ?: return@withProject toolResult("No Action class named $name (the journal's ${journal.definition}) under $root.", isError = true)
                if (found.leaf) {
                    return@withProject toolResult("$name is a leaf (no ports): there is no flow to work with.", isError = true)
                }
                if (found.bodyError != null || found.definition.body == null) {
                    return@withProject toolResult("$name's invoke body doesn't parse; run `check` and fix it first.", isError = true)
                }
                nonActionPorts(found)?.let { return@withProject toolResult(it, isError = true) }
                val testDir = testDirOf(root, found, project.testRoots, arguments.string("test_dir"))
                    ?: return@withProject toolResult("$name isn't under src/main/; pass test_dir.", isError = true)
                val packageName = found.file.packageFqName.asString()
                val header = if (packageName.isEmpty()) "" else "package $packageName\n\n"
                val runName = arguments.string("name")?.takeIf { it.isNotBlank() }?.let(Replay::runName) ?: Replay.runName(journalPath.fileName.toString())
                val generated = Replay.generate(found.definition, journal, runName, source = root.relativizeOrSelf(journalPath), constructor = !hasAssembly(found), testAnnotation = testAnnotationIn(root.toFile()))
                testDir.mkdirs()
                val written = listOf(
                    File(testDir, "${Recording.JOURNAL_CLASS}.kt").apply { writeText(header + Recording.journalSource()) },
                    File(testDir, "${generated.className}.kt").apply { writeText(header + generated.code) },
                )
                val definition = flowGraphOf(root, project).definitions.first { it.name == name }
                val trace = RunTrace.of(definition, journal)
                toolResult(buildString {
                    append("Wrote:\n").append(written.joinToString("\n") { "  ${root.relativizeOrSelf(it.toPath())}" })
                    if (generated.missing.isNotEmpty()) {
                        append("\n\nThe recorder couldn't write these values as Kotlin; the test has a TODO for each, fill them in: ")
                        append(generated.missing.joinToString())
                    }
                    append("\n\nAgainst the code as it is now: ")
                    append(
                        when (trace.status) {
                            RunTrace.Status.Diverged -> "the test will FAIL. " + trace.format().lines().last()
                            else -> "the code still makes this run, so the test should pass."
                        },
                    )
                    append("\nRun it with the project's tests (e.g. ./gradlew test --tests '*${generated.className}').")
                }, isError = false)
            }
        },
    )

    private fun flowGraphOf(root: Path, project: StandaloneProject): FlowGraph {
        val definitions = project.definitions()
        return FlowGraph(
            definitions = definitions.map { (file, definition, bodyError, _, leaf) ->
                FlowGraph.definitionOf(
                    definition,
                    file = root.relativizeOrSelf(Paths.get(file.virtualFilePath)),
                    error = if (leaf) LEAF_NOTE else bodyError?.let { "doesn't match the shape; run check for where and why" },
                ).copy(leaf = leaf)
            },
            palette = FlowGraph.paletteOf(project.palette()),
            wiring = project.wiring(definitions) { root.relativizeOrSelf(it) },
        )
    }

    // ---- Plumbing ----

    /** Why code can't be generated around [found]: it would pass `Action`s to ports that aren't; null when all are. */
    private fun nonActionPorts(found: StandaloneProject.Definition): String? =
        found.definition.declaredTypes?.nonActionPorts?.takeIf { it.isNotEmpty() }?.let { ports ->
            "${found.definition.name} has ports that aren't Actions (${ports.joinToString()}), so the generated code wouldn't compile. Declare them as com.genovich.components.Action first."
        }

    /** Whether `<Name>Assembly.kt` sits next to the class (generated wiring), else it's wired by hand. */
    private fun hasAssembly(found: StandaloneProject.Definition): Boolean =
        File(File(found.file.virtualFilePath).parentFile, "${found.definition.name}${com.genovich.visualide.actions.ActionDefinition.ASSEMBLY_SUFFIX}.kt").exists()

    /**
     * The `@Test` annotation the project's tests already use (`org.junit.Test` in JetNews,
     * `kotlin.test.Test` in the demo), read from their imports under [root]; `kotlin.test.Test` if none.
     */
    private fun testAnnotationIn(root: File): String {
        val known = listOf("kotlin.test.Test", "org.junit.Test", "org.junit.jupiter.api.Test")
        val counts = root.walkTopDown().filter { it.isFile && it.extension == "kt" && "${File.separator}test${File.separator}" in it.path }
            .flatMap { file -> file.useLines { lines -> lines.filter { it.startsWith("import ") }.map { it.removePrefix("import ").trim() }.toList() } }
            .filter { it in known }
            .groupingBy { it }.eachCount()
        return counts.maxByOrNull { it.value }?.key ?: known.first()
    }

    /**
     * Where generated test code for [found] goes: [override] (plus package folders), the module's JVM
     * tests in Multiplatform ([testRoots]), or its source folder under src/test/.
     */
    private fun testDirOf(root: Path, found: StandaloneProject.Definition, testRoots: List<Path>, override: String?): File? {
        val packagePath = found.file.packageFqName.asString().replace('.', File.separatorChar)
        override?.let { return root.resolve(it).toFile().resolve(packagePath) }
        // Multiplatform: `<module>/src/jvmTest/kotlin` for anything under `<module>/src`.
        testRoots.firstOrNull { File(found.file.virtualFilePath).toPath().startsWith(it.parent.parent) }
            ?.let { return it.toFile().resolve(packagePath) }
        val path = File(found.file.virtualFilePath).parentFile.path
        val marker = "${File.separator}src${File.separator}main${File.separator}"
        if (marker !in path) return null
        return File(path.replaceFirst(marker, "${File.separator}src${File.separator}test${File.separator}"))
    }

    private fun pathArgument(arguments: JsonObject): Path? =
        arguments.string("path")?.let { defaultDirectory.resolve(it).toAbsolutePath().normalize() }

    private fun withProject(arguments: JsonObject, block: (Path, StandaloneProject) -> JsonObject): JsonObject {
        val target = pathArgument(arguments) ?: defaultDirectory
        val root = GradleRoot.of(target)
            ?: return toolResult("No Gradle project at or above $target (no settings.gradle(.kts) or build.gradle(.kts)).", isError = true)
        return openProject(root).use { project -> block(root.toPath(), project) }
    }

    /**
     * Whether the host draws MCP Apps, as its `initialize` says (`capabilities.extensions`). A host
     * that doesn't gets no graph in `structuredContent`: Claude Code hands it to the model, and a
     * real app's graph (JetNews: ~75k characters) is more than a tool result may hold.
     */
    private var hostDrawsApps = false

    private fun supportsApps(params: JsonObject): Boolean =
        ((params["capabilities"] as? JsonObject)?.get("extensions") as? JsonObject)?.containsKey(MCP_APPS_EXTENSION) == true

    /** [graph] as `structuredContent` for an MCP App to draw, or nothing when the host draws none. */
    private fun drawable(graph: () -> String): JsonObject? =
        if (hostDrawsApps) json.parseToJsonElement(graph()).jsonObject else null

    private fun toolResult(text: String, isError: Boolean, structured: JsonObject? = null) = buildJsonObject {
        putJsonArray("content") { add(buildJsonObject { put("type", "text"); put("text", text) }) }
        structured?.let { put("structuredContent", it) }
        put("isError", isError)
    }

    private fun result(id: JsonElement, result: JsonObject) = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("result", result)
    }

    private fun error(id: JsonElement, code: Int, message: String) = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        putJsonObject("error") {
            put("code", code)
            put("message", message)
        }
    }

    private fun describeFailure(t: Throwable): String =
        generateSequence(t) { it.cause }.mapNotNull { it.message?.lineSequence()?.firstOrNull() }.distinct().take(4)
            .joinToString("\n  caused by: ").ifEmpty { t::class.qualifiedName.orEmpty() }

    companion object {
        val SUPPORTED_PROTOCOLS = listOf("2025-06-18", "2025-03-26", "2024-11-05")

        /** MCP Apps (the `io.modelcontextprotocol/ui` extension): the viewer as an in-chat view. */
        const val MCP_APPS_EXTENSION = "io.modelcontextprotocol/ui"
        const val MCP_APP_MIME_TYPE = "text/html;profile=mcp-app"
        const val FLOW_VIEW_URI = "ui://visual-ide/flow"

        private val INSTRUCTIONS = """
            Visual IDE reads functions-based Kotlin (com.genovich.components Action classes) as flow diagrams.
            After editing an Action class run `check`; `parse` shows how the engine reads a class; `generate`
            writes its <Name>Assembly.kt and <Name>UiStateFlow.kt; `show_flow` draws the flow for the user.
            Runs: `record` sets up recording a run in a test, `trace_run` draws a recorded run on the flow,
            `replay` turns it into a regression test (the replay skill).
            The shape rules are in the functions-based skill.
        """.trimIndent()

        /**
         * How the user gets to see a view written to [file]. In a cloud session the file is on a machine
         * they have no access to, so the link alone would lead nowhere.
         */
        private fun openIt(file: File) =
            "file://${file.path} (open it in a browser). If you run in the cloud, the user can't open that " +
                "file: publish it unchanged as a private artifact, or attach it to your reply."

        private fun props(vararg properties: Pair<String, JsonObject>) = JsonObject(properties.toMap())

        private fun stringProperty(description: String) = buildJsonObject {
            put("type", "string")
            put("description", description)
        }

        private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
        private fun JsonObject.boolean(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull

        private fun String.withFinalNewline() = if (endsWith("\n")) this else "$this\n"

        private fun Path.relativizeOrSelf(path: Path): String =
            if (path.startsWith(this)) relativize(path).toString() else path.toString()
    }
}

/** The standalone viewer (`viewer/visual-ide-viewer.html`, bundled as a resource) with a graph baked in, as `viewer/embed.mjs` does. */
object Viewer {
    private const val SLOT = """<script type="application/json" id="visual-ide-graph"></script>"""

    /** The page as shipped, with an empty slot: what the MCP App serves; the graph arrives as the tool result. */
    fun page(): String = checkNotNull(Viewer::class.java.getResource("/visual-ide-viewer.html")) { "viewer not bundled" }.readText()

    fun embed(graph: FlowGraph): String {
        val viewer = page()
        check(SLOT in viewer) { "viewer has no empty graph slot" }
        // Escaping `<` keeps a `</script>` inside the code strings from closing the element early.
        val json = GraphJson.write(graph).replace("<", "\\u003c")
        return viewer
            .replace(SLOT, """<script type="application/json" id="visual-ide-graph">$json</script>""")
            .replace("<title>Visual IDE flow viewer</title>", "<title>${graph.definitions.joinToString { it.name }} · Visual IDE</title>")
    }
}

/** A class name as the tools match it: `com.example.Foo` and `Foo` both name `Foo`. */
internal fun simpleClassName(name: String): String = name.trim().substringAfterLast('.')
