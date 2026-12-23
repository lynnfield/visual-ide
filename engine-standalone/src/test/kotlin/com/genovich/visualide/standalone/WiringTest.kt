package com.genovich.visualide.standalone

import com.genovich.visualide.graph.FlowGraph
import com.genovich.visualide.graph.GraphJson
import org.assertj.core.api.Assertions.assertThat
import org.junit.ClassRule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Which flow each port runs, read from the code that wires the app ([WiringReader]). */
class WiringTest {

    companion object {
        @ClassRule
        @JvmField
        val temporary = TemporaryFolder()

        /** Three flows; `run`, `create` and `edit` are ports no class is named after. */
        private val flows = """
            package app

            import com.genovich.components.Action

            class Shop(val run: Action<Unit, Unit>, val close: Action<Unit, Unit>) : Action<Unit, Unit>() {
                override suspend fun invoke(input: Unit) { run(input) }
            }
            class Manage(val create: Action<Unit, Int>, val save: Action<Int, Unit>) : Action<Unit, Unit>() {
                override suspend fun invoke(input: Unit) { save(create(input)) }
            }
            class Form(val edit: Action<Unit, Int>) : Action<Unit, Int>() {
                override suspend fun invoke(input: Unit): Int = edit(input)
            }
        """.trimIndent()
    }

    /** Reads [wiring] as a file the engine can't analyse: its other names don't resolve. */
    private fun wiringOf(wiring: String, extra: String = ""): List<FlowGraph.WiredFlow> {
        val sources = temporary.newFolder()
        File(sources, "Flows.kt").writeText(flows)
        if (extra.isNotEmpty()) File(sources, "Extra.kt").writeText("package app\n\n$extra")
        val app = temporary.newFolder()
        File(app, "main.kt").writeText(wiring.trimIndent())
        return StandaloneProject.open(
            listOf(sources.toPath()), GuessGameHeadlessTest.componentsLibrary(), jvmTarget = "21", wiringRoots = listOf(app.toPath()),
        ).use { project -> project.wiring(project.definitions()) { it.fileName.toString() } }
    }

    /** `Shop(run=Manage(create=Form))`; `~x` marks a flow that arrives inside `x`. */
    private fun List<FlowGraph.WiredFlow>.shape(index: Int): String = this[index].run {
        definition + if (ports.isEmpty()) "" else ports.entries.joinToString(prefix = "(", postfix = ")") { (port, target) ->
            "$port=${shape(target)}" + (via[port]?.let { "~$it" } ?: "")
        }
    }
    private fun List<FlowGraph.WiredFlow>.roots(): List<String> {
        val used = flatMap { it.ports.values }.toSet()
        return indices.filter { it !in used }.map { shape(it) }
    }

    @Test
    fun `reads constructor calls, named, positional and nested`() {
        val wiring = wiringOf("""
            fun main() {
                val shop = Shop(
                    run = Manage(Form(show()), save = store::save),
                    close = show(),
                )
            }
        """)
        assertThat(wiring.roots()).containsExactly("Shop(run=Manage(create=Form))")
        assertThat(wiring.single { it.definition == "Shop" }).extracting({ it.file }, { it.line }).containsExactly("main.kt", 2)
    }

    @Test
    fun `follows vals, destructured pairs, local functions and references`() {
        val wiring = wiringOf("""
            fun main() {
                fun form() = Form(show())
                val (manage, state) = Manage(form(), save) to flow
                val shop = Shop(run = manage::invoke, close = state)
            }
        """)
        assertThat(wiring.roots()).containsExactly("Shop(run=Manage(create=Form))")
    }

    @Test
    fun `sees through a flow's own wiring function, and names the line that calls it`() {
        val wiring = wiringOf(
            wiring = """
                fun main() {
                    val shop = Shop(run = Manage(create = Form(show()) to state, save = {}) to state)
                }
            """,
            extra = """
                import com.genovich.components.Action
                fun Manage(create: Pair<Action<Unit, Int>, Int>, save: Action<Int, Unit>) = Manage(create.first, save) to create.second
                fun Shop(run: Pair<Action<Unit, Unit>, Int>, close: Action<Unit, Unit> = run.first) = Shop(run.first, close)
            """.trimIndent(),
        )
        assertThat(wiring.roots()).describedAs("the wiring functions read on their own add nothing")
            .containsExactly("Shop(run=Manage(create=Form), close=Manage(create=Form))")
        assertThat(wiring.map { it.file }.toSet()).containsExactly("main.kt")
    }

    @Test
    fun `an adapter or a decorator around one flow runs it, and is named`() {
        val wiring = wiringOf("""
            fun main() {
                val shop = Shop(
                    run = remember { Manage(create = Adapter { unit -> form(unit) }, save = {}) },
                    close = Logged(tracker, show()),
                )
            }
            val form = Form(show())
        """)
        assertThat(wiring.roots()).containsExactly("Shop(run=Manage(create=Form~Adapter)~remember)")
    }

    @Test
    fun `a project's own wrapper runs the flow only when that is the one piece of code it takes`() {
        val wiring = wiringOf(
            wiring = """
                val shop = Shop(run = Manage(Logged("x", Form(show())), {}), close = Both(first = Form(show()), then = { println() }))
            """,
            extra = """
                import com.genovich.components.Action
                class Logged(val name: String, val inner: Action<Unit, Int>) : suspend (Unit) -> Int {
                    override suspend fun invoke(input: Unit): Int = inner(input)
                }
                class Both(val first: Action<Unit, Int>, val then: () -> Unit) : suspend (Unit) -> Unit {
                    override suspend fun invoke(input: Unit) { first(input); then() }
                }
            """.trimIndent(),
        )
        assertThat(wiring.roots()).containsExactly("Shop(run=Manage(create=Form~Logged))")
    }

    @Test
    fun `follows a typealias, and a call on a paired flow`() {
        val wiring = wiringOf(
            wiring = """
                fun wire(create: Pair<Action<Unit, Int>, Int>) = ManageItems(create = Adapter { create.first(it) }, save = {})
                val shop = Shop(run = wire(Form(show()) to state), close = show())
            """,
            extra = "typealias ManageItems = Manage",
        )
        assertThat(wiring.roots()).containsExactly("Shop(run=Manage(create=Form~Adapter))")
    }

    @Test
    fun `leaves out what it can't follow`() {
        val wiring = wiringOf("""
            fun main(form: Form) {
                Shop(run = if (fast) Manage(Form(show()), {}) else other, close = Both(Form(show()), Manage(form, {})))
            }
        """)
        assertThat(wiring.none { it.definition == "Shop" }).describedAs("neither port is known").isTrue()
        assertThat(wiring.roots()).containsExactly("Manage(create=Form)")
    }

    @Test
    fun `one flow wired two ways is two entries, and recursion ends`() {
        val wiring = wiringOf("""
            val a = Shop(run = Manage(Form(show()), {}), close = show())
            val b = Shop(run = Shop(run = show(), close = Manage(Form(show()), {})), close = show())
            val loop = Shop(run = loop, close = loop)
            fun again() = Shop(run = again(), close = show())
        """)
        assertThat(wiring.roots()).containsExactlyInAnyOrder(
            "Shop(run=Manage(create=Form))", "Shop(run=Shop(close=Manage(create=Form)))",
        )
    }

    @Test
    fun `the graph JSON carries it, and leaves the key out without any`() {
        val wired = FlowGraph.WiredFlow("Shop", "main.kt", 3, mapOf("run" to 1), mapOf("run" to "remember"))
        assertThat(GraphJson.write(FlowGraph(emptyList(), wiring = listOf(wired)), pretty = false))
            .contains(""""wiring":[{"definition":"Shop","file":"main.kt","line":3,"ports":{"run":1},"via":{"run":"remember"}}]""")
        assertThat(GraphJson.write(FlowGraph(emptyList()))).doesNotContain("wiring")
    }
}
