package com.genovich.visualide.standalone

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream

/**
 * The plugin's MCP server over its real stdio framing (one JSON-RPC message per line), on a copy
 * of the demo project: the tools answer, and `generate` writes GuessGame's assembly and UI-state
 * flow byte for byte as the demo project has them.
 */
class McpServerTest {

    @get:Rule
    val temporary = TemporaryFolder()

    private val repoRoot = GuessGameHeadlessTest.repoRoot

    private fun serve(projectDir: File, vararg requests: String): List<JsonObject> {
        val output = ByteArrayOutputStream()
        val input = requests.joinToString("\n", postfix = "\n").reader().buffered()
        fun sourceRoots(root: File) = listOf(File(root, "src/main/kotlin"), File(repoRoot, "annotations/src/main/kotlin")).map(File::toPath)
        McpServer(
            input,
            PrintStream(output, true, Charsets.UTF_8),
            projectDir.toPath(),
            openProject = { root -> StandaloneProject.open(sourceRoots(root), GuessGameHeadlessTest.componentsLibrary(), "21") },
            openAtRevision = { root, revision, scratch ->
                StandaloneProject.open(
                    GitRevision.materialize(root, sourceRoots(root), revision, scratch),
                    GuessGameHeadlessTest.componentsLibrary(),
                    "21",
                )
            },
        ).run()
        return output.toString(Charsets.UTF_8).lines().filter { it.isNotBlank() }.map { Json.parseToJsonElement(it).jsonObject }
    }

    /** An `initialize` from a host that draws MCP Apps: only such a host gets the graph in `structuredContent`. */
    private val initializeWithApps =
        """{"jsonrpc":"2.0","id":0,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{"extensions":{"io.modelcontextprotocol/ui":{"mimeTypes":["text/html;profile=mcp-app"]}}},"clientInfo":{"name":"test","version":"0"}}}"""

    private fun call(id: Int, tool: String, arguments: String = "{}") =
        """{"jsonrpc":"2.0","id":$id,"method":"tools/call","params":{"name":"$tool","arguments":$arguments}}"""

    private fun JsonObject.text() = this["result"]!!.jsonObject["content"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content
    private fun JsonObject.isError() = this["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean

    private fun demoCopy(): File {
        val copy = temporary.newFolder("GuessGameDemo")
        File(repoRoot, "demo/GuessGameDemo").copyRecursively(copy) { _, _ -> OnErrorAction.SKIP }
        File(copy, "build").deleteRecursively()
        return copy
    }

    @Test
    fun `initialize, list tools, answer check, parse and palette`() {
        val project = demoCopy()
        val responses = serve(
            project,
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"test","version":"0"}}}""",
            """{"jsonrpc":"2.0","method":"notifications/initialized"}""",
            """{"jsonrpc":"2.0","id":2,"method":"tools/list"}""",
            call(3, "check"),
            call(4, "parse", """{"class":"GuessGame"}"""),
            call(5, "palette"),
            """{"jsonrpc":"2.0","id":6,"method":"nope"}""",
        )
        assertThat(responses.map { it["id"]!!.jsonPrimitive.content }).containsExactly("1", "2", "3", "4", "5", "6")
        assertThat(responses[0]["result"]!!.jsonObject["protocolVersion"]!!.jsonPrimitive.content).isEqualTo("2025-06-18")
        assertThat(responses[1]["result"]!!.jsonObject["tools"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content })
            .containsExactly("check", "parse", "palette", "generate", "graph", "show_flow", "flow_diff", "record", "trace_run", "replay")
        assertThat(responses[2].text()).startsWith("OK: 1 Action class in 4 functions-based files")
        assertThat(responses[2]["result"]!!.jsonObject["structuredContent"]!!.jsonObject["ok"]!!.jsonPrimitive.boolean).isTrue()
        assertThat(responses[3].text())
            .contains("class GuessGame (src/main/kotlin/specimen/GuessGame.kt:5)")
            .contains("port askGuess: Action<kotlin.Int, kotlin.Int>  [T-function]")
            .contains("port compare: Action<kotlin.Pair<kotlin.Int, kotlin.Int>, specimen.Comparison>\n")
            .contains("        step 2: Tuple pair")
        assertThat(responses[4].text()).contains("loop  com.genovich.components.updateLoopUntil(initial)")
        assertThat(responses[5]["error"]!!.jsonObject["code"]!!.jsonPrimitive.content).isEqualTo("-32601")
    }

    @Test
    fun `generate writes the demo's assembly and UI-state flow byte for byte`() {
        val project = demoCopy()
        val specimen = File(project, "src/main/kotlin/specimen")
        File(specimen, "GuessGameAssembly.kt").delete()
        File(specimen, "GuessGameUiStateFlow.kt").delete()
        // Without the assembly the T-functions are unknown: name them.
        val response = serve(project, call(1, "generate", """{"class":"GuessGame","t_functions":["askGuess","showResult"],"write":true}""")).single()
        assertThat(response.isError()).isFalse()
        val demo = File(repoRoot, "demo/GuessGameDemo/src/main/kotlin/specimen")
        for (name in listOf("GuessGameAssembly.kt", "GuessGameUiStateFlow.kt")) {
            assertThat(File(specimen, name).readText()).describedAs(name).isEqualTo(File(demo, name).readText())
        }
        assertThat(response.text()).contains("// ---- GuessGame.kt\n" + File(demo, "GuessGame.kt").readText())
    }

    @Test
    fun `show_flow writes the viewer with the graph embedded`() {
        val project = demoCopy()
        val response = serve(project, call(1, "show_flow")).single()
        val html = File(project, "build/visual-ide/flow.html")
        assertThat(response.text()).startsWith("Wrote ${html.path}")
        assertThat(html.readText())
            .contains("<title>GuessGame · Visual IDE</title>")
            .contains("""<script type="application/json" id="visual-ide-graph">{""")
    }

    @Test
    fun `show_flow is an MCP App, linking the viewer resource and returning the graph`() {
        val project = demoCopy()
        val responses = serve(
            project,
            initializeWithApps,
            """{"jsonrpc":"2.0","id":2,"method":"tools/list"}""",
            """{"jsonrpc":"2.0","id":3,"method":"resources/list"}""",
            """{"jsonrpc":"2.0","id":4,"method":"resources/read","params":{"uri":"ui://visual-ide/flow"}}""",
            call(5, "show_flow"),
            """{"jsonrpc":"2.0","id":6,"method":"resources/read","params":{"uri":"ui://visual-ide/nope"}}""",
        )
        val capabilities = responses[0]["result"]!!.jsonObject["capabilities"]!!.jsonObject
        assertThat(capabilities).containsKey("resources")

        val showFlow = responses[1]["result"]!!.jsonObject["tools"]!!.jsonArray.map { it.jsonObject }
            .single { it["name"]!!.jsonPrimitive.content == "show_flow" }
        val meta = showFlow["_meta"]!!.jsonObject
        assertThat(meta["ui"]!!.jsonObject["resourceUri"]!!.jsonPrimitive.content).isEqualTo("ui://visual-ide/flow")
        assertThat(meta["ui/resourceUri"]!!.jsonPrimitive.content).isEqualTo("ui://visual-ide/flow")

        val listed = responses[2]["result"]!!.jsonObject["resources"]!!.jsonArray.single().jsonObject
        assertThat(listed["uri"]!!.jsonPrimitive.content).isEqualTo("ui://visual-ide/flow")
        assertThat(listed["mimeType"]!!.jsonPrimitive.content).isEqualTo("text/html;profile=mcp-app")

        val page = responses[3]["result"]!!.jsonObject["contents"]!!.jsonArray.single().jsonObject
        assertThat(page["mimeType"]!!.jsonPrimitive.content).isEqualTo("text/html;profile=mcp-app")
        assertThat(page["text"]!!.jsonPrimitive.content)
            .contains("ui/initialize")
            .contains("""<script type="application/json" id="visual-ide-graph"></script>""")

        val result = responses[4]["result"]!!.jsonObject
        assertThat(responses[4].isError()).isFalse()
        val graph = result["structuredContent"]!!.jsonObject
        assertThat(graph["format"]!!.jsonPrimitive.content).isEqualTo("visual-ide.graph")
        val guessGame = graph["definitions"]!!.jsonArray.single().jsonObject
        assertThat(guessGame["name"]!!.jsonPrimitive.content).isEqualTo("GuessGame")
        assertThat(guessGame["inputType"]!!.jsonPrimitive.content).isEqualTo("kotlin.Int")
        assertThat(responses[4].text()).startsWith("Wrote ")

        assertThat(responses[5]["error"]!!.jsonObject["code"]!!.jsonPrimitive.content).isEqualTo("-32002")
    }

    @Test
    fun `a host that draws no MCP Apps gets the text, not the graph`() {
        val project = demoCopy()
        val (_, shown, run) = serve(
            project,
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"test","version":"0"}}}""",
            call(2, "show_flow"),
            call(3, "trace_run", """{"journal":"journals/win.journal.json"}"""),
        )
        listOf(shown, run).forEach { response ->
            assertThat(response.isError()).isFalse()
            assertThat(response["result"]!!.jsonObject).doesNotContainKey("structuredContent")
        }
        assertThat(shown.text()).startsWith("Wrote ").contains("flow.html")
        assertThat(File(project, "build/visual-ide/flow.html").readText()).contains("GuessGame")
    }

    @Test
    fun `tools take a class by its fully qualified name too`() {
        val project = demoCopy()
        val (parsed, missing) = serve(
            project,
            call(1, "parse", """{"class":"specimen.GuessGame"}"""),
            call(2, "parse", """{"class":"specimen.Nope"}"""),
        )
        assertThat(parsed.isError()).isFalse()
        assertThat(parsed.text()).startsWith("class GuessGame (")
        assertThat(missing.isError()).isTrue()
    }

    private fun git(dir: File, vararg args: String) {
        val process = ProcessBuilder(listOf("git", "-c", "user.name=test", "-c", "user.email=test@example.com", "-c", "commit.gpgsign=false") + args)
            .directory(dir).redirectErrorStream(true).start()
        val out = process.inputStream.readAllBytes().toString(Charsets.UTF_8)
        check(process.waitFor() == 0) { "git ${args.joinToString(" ")}: $out" }
    }

    @Test
    fun `flow_diff compares the working tree with a git revision`() {
        val project = demoCopy()
        git(project, "init", "-q")
        git(project, "add", ".")
        git(project, "commit", "-q", "-m", "base")

        // A new step: every guess goes through `audit` before it is compared.
        val file = File(project, "src/main/kotlin/specimen/GuessGame.kt")
        file.writeText(
            file.readText()
                .replace(
                    "val `compare`: com.genovich.components.Action<kotlin.Pair<kotlin.Int, kotlin.Int>, specimen.Comparison>,",
                    "val `audit`: com.genovich.components.Action<kotlin.Pair<kotlin.Int, kotlin.Int>, kotlin.Pair<kotlin.Int, kotlin.Int>>,\n" +
                        "val `compare`: com.genovich.components.Action<kotlin.Pair<kotlin.Int, kotlin.Int>, specimen.Comparison>,",
                )
                .replace(
                    "        val step3 = `compare`(step2)\n        val step4 = when (val branch = step3) {",
                    "        val step3 = `audit`(step2)\n        val step4 = `compare`(step3)\n        val step5 = when (val branch = step4) {",
                )
                .replace("    }\n        step4\n    }\n}", "    }\n        step5\n    }\n}"),
        )

        val (explicit, changed, missing) = serve(
            project,
            initializeWithApps,
            call(1, "flow_diff", """{"base":"HEAD"}"""),
            call(2, "flow_diff"),
            call(3, "flow_diff", """{"base":"nope"}"""),
        ).let { Triple(it[1], it[2], it[3]) }
        assertThat(explicit.text()).describedAs("base defaults to HEAD").isEqualTo(changed.text())
        assertThat(changed.text())
            .startsWith("Flow changes since HEAD:")
            .contains("GuessGame: changed")
            .contains("port added: audit (kotlin.Pair<kotlin.Int, kotlin.Int> → kotlin.Pair<kotlin.Int, kotlin.Int>)")
            .contains("added 0.0.2: Action audit")
            .doesNotContain("removed")
        val definition = changed["result"]!!.jsonObject["structuredContent"]!!.jsonObject["definitions"]!!.jsonArray.single().jsonObject
        assertThat(definition["diff"]!!.jsonObject["status"]!!.jsonPrimitive.content).isEqualTo("changed")
        val audit = definition["nodes"]!!.jsonArray.map { it.jsonObject }.single { it["id"]!!.jsonPrimitive.content == "0.0.2" }
        assertThat(audit["attrs"]!!.jsonObject["diff"]!!.jsonPrimitive.content).isEqualTo("added")
        // Hosts without MCP Apps get the same marked flow as a file.
        assertThat(changed.text()).contains("The changes drawn on the flow: file://")
        assertThat(changed.text()).contains("publish it unchanged as a private artifact")
        assertThat(File(project, "build/visual-ide/diff.html").readText()).contains("\"diff\"").contains("audit")

        assertThat(missing.isError()).isTrue()
        assertThat(missing.text()).startsWith("No commit named `nope`")
    }

    @Test
    fun `record writes the demo's recorder files byte for byte`() {
        val project = demoCopy()
        val testDir = File(project, "src/test/kotlin/specimen")
        val expected = listOf("RunJournal.kt", "GuessGameRecording.kt").associateWith { File(testDir, it).readText() }
        expected.keys.forEach { File(testDir, it).delete() }

        val (response) = serve(project, call(1, "record", """{"class":"GuessGame"}"""))

        assertThat(response.isError()).isFalse()
        assertThat(response.text()).contains("src/test/kotlin/specimen/GuessGameRecording.kt")
        expected.forEach { (file, text) -> assertThat(File(testDir, file).readText()).isEqualTo(text) }
    }

    @Test
    fun `record wraps a class whose types are ActionBase, and refuses ports that aren't Actions`() {
        val project = demoCopy()
        File(project, "src/main/kotlin/specimen/Based.kt").writeText(
            """
            package specimen

            import com.genovich.components.ActionBase

            class Based(val load: ActionBase<Unit, Int>, val show: ActionBase<Int, Unit>) : ActionBase<Unit, Unit> {
                override suspend fun invoke(input: Unit) = show(load(input))
            }

            class Suspending(val load: suspend () -> Int, val show: ActionBase<Int, Unit>) : ActionBase<Unit, Unit> {
                override suspend fun invoke(input: Unit) = show(load())
            }
            """.trimIndent(),
        )
        val (recorded, refused, generated) = serve(
            project,
            call(1, "record", """{"class":"Based"}"""),
            call(2, "record", """{"class":"Suspending"}"""),
            call(3, "generate", """{"class":"Suspending","write":true}"""),
        )

        assertThat(recorded.isError()).describedAs(recorded.text()).isFalse()
        val roots = listOf(File(project, "src/main/kotlin").toPath(), File(GuessGameHeadlessTest.repoRoot, "annotations/src/main/kotlin").toPath()) +
            listOf("BasedRecording.kt", "RunJournal.kt").map { File(project, "src/test/kotlin/specimen/$it").toPath() }
        StandaloneProject.open(roots, GuessGameHeadlessTest.componentsLibrary(), "21").use { opened ->
            val files = opened.files.filter { it.name in setOf("Based.kt", "BasedRecording.kt", "RunJournal.kt") }
            assertThat(files).hasSize(3)
            assertThat(files.flatMap { opened.compilerErrors(it) }).isEmpty()
        }
        listOf(refused, generated).forEach {
            assertThat(it.isError()).isTrue()
            assertThat(it.text()).startsWith("Suspending has ports that aren't Actions (load)")
        }
        assertThat(File(project, "src/main/kotlin/specimen/SuspendingAssembly.kt")).doesNotExist()
    }

    @Test
    fun `trace_run places the demo's recorded win on the flow, and finds where a change breaks it`() {
        val project = demoCopy()
        val (_, win, missing) = serve(
            project,
            initializeWithApps,
            call(1, "trace_run", """{"journal":"journals/win.journal.json"}"""),
            call(2, "trace_run", """{"journal":"journals/nope.json"}"""),
        )
        assertThat(win.isError()).isFalse()
        assertThat(win.text())
            .startsWith("Run of specimen.GuessGame: 9 recorded call(s) placed on the flow")
            .contains("#0 0.0.0 askGuess [T]: 42 -> 50")
            .contains("#2 0.0.3.1.0 showResult [T]: TooHigh -> kotlin.Unit")
            .contains("#8 0.0.3.2.0 showResult [T]: Correct -> kotlin.Unit")
            .contains("Finished: the flow returned after exactly the recorded calls.")
            .contains("build/visual-ide/run.html")
        val run = win["result"]!!.jsonObject["structuredContent"]!!.jsonObject["definitions"]!!.jsonArray.first().jsonObject["run"]!!.jsonObject
        assertThat(run["status"]!!.jsonPrimitive.content).isEqualTo("finished")
        assertThat(run["visits"]!!.jsonObject["0.0"]!!.jsonPrimitive.content).isEqualTo("3")
        assertThat(run["calls"]!!.jsonArray).hasSize(9)
        assertThat(File(project, "build/visual-ide/run.html").readText()).contains("\"run\"")
        assertThat(missing.isError()).isTrue()

        // A planted bug: compare gets the guess first. The old recording shows where it bites.
        val game = File(project, "src/main/kotlin/specimen/GuessGame.kt")
        game.writeText(game.readText().replace("val step2 = state.to(step1)", "val step2 = step1.to(state)"))
        val (changed) = serve(project, call(3, "trace_run", """{"journal":"journals/win.journal.json"}"""))
        assertThat(changed.text()).contains("DIVERGED at 0.0.2 (recorded call #1): `compare` gets (50, 42) here, the recording has (42, 50)")
    }

    @Test
    fun `replay writes the demo's replay test byte for byte, and says when the code no longer makes the run`() {
        val project = demoCopy()
        val testDir = File(project, "src/test/kotlin/specimen")
        val expected = listOf("RunJournal.kt", "GuessGameWinReplayTest.kt").associateWith { File(testDir, it).readText() }
        expected.keys.forEach { File(testDir, it).delete() }

        val (response) = serve(project, call(1, "replay", """{"journal":"journals/win.journal.json"}"""))

        assertThat(response.isError()).isFalse()
        assertThat(response.text()).contains("the code still makes this run")
        expected.forEach { (file, text) -> assertThat(File(testDir, file).readText()).isEqualTo(text) }

        val game = File(project, "src/main/kotlin/specimen/GuessGame.kt")
        game.writeText(game.readText().replace("val step2 = state.to(step1)", "val step2 = step1.to(state)"))
        val (broken) = serve(project, call(2, "replay", """{"journal":"journals/win.journal.json","name":"before fix"}"""))
        assertThat(broken.text())
            .contains("src/test/kotlin/specimen/GuessGameBeforeFixReplayTest.kt")
            .contains("the test will FAIL. DIVERGED at 0.0.2 (recorded call #1): `compare` gets (50, 42) here, the recording has (42, 50)")
    }

    @Test
    fun `a tool failure is a tool error, not a dead server`() {
        val project = demoCopy()
        val responses = serve(project, call(1, "generate", """{"class":"Nope"}"""), call(2, "check"))
        assertThat(responses[0].isError()).isTrue()
        assertThat(responses[0].text()).isEqualTo("No Action class named Nope.")
        assertThat(responses[1].isError()).isFalse()
    }
}
