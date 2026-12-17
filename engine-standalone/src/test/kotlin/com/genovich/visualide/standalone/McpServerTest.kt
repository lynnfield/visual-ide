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
        McpServer(input, PrintStream(output, true, Charsets.UTF_8), projectDir.toPath()) { root ->
            StandaloneProject.open(
                sourceRoots = listOf(File(root, "src/main/kotlin"), File(repoRoot, "annotations/src/main/kotlin")).map(File::toPath),
                classpath = GuessGameHeadlessTest.componentsLibrary(),
                jvmTarget = "21",
            )
        }.run()
        return output.toString(Charsets.UTF_8).lines().filter { it.isNotBlank() }.map { Json.parseToJsonElement(it).jsonObject }
    }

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
            .containsExactly("check", "parse", "palette", "generate", "graph", "show_flow")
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
    fun `a tool failure is a tool error, not a dead server`() {
        val project = demoCopy()
        val responses = serve(project, call(1, "generate", """{"class":"Nope"}"""), call(2, "check"))
        assertThat(responses[0].isError()).isTrue()
        assertThat(responses[0].text()).isEqualTo("No Action class named Nope.")
        assertThat(responses[1].isError()).isFalse()
    }
}
