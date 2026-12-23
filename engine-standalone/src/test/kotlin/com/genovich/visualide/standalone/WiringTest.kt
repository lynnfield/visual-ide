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
    private fun wiringOf(wiring: String, extra: String = ""): List<FlowGraph.WiredFlow> =
        read(wiring, extra) { project -> project.wiring { it.fileName.toString() } }

    /** The ports [wiring] makes T-functions, as `Flow.port`. */
    private fun shownIn(wiring: String, extra: String = ""): List<String> = read(wiring, extra) { project ->
        project.definitions().flatMap { found -> found.definition.portDefaults.keys.map { "${found.definition.name}.$it" } }
    }

    private fun <T> read(wiring: String, extra: String, read: (StandaloneProject) -> T): T {
        val sources = temporary.newFolder()
        File(sources, "Flows.kt").writeText(flows)
        if (extra.isNotEmpty()) File(sources, "Extra.kt").writeText("package app\n\n$extra")
        val app = temporary.newFolder()
        File(app, "main.kt").writeText(wiring.trimIndent())
        return StandaloneProject.open(
            listOf(sources.toPath()), GuessGameHeadlessTest.componentsLibrary(), jvmTarget = "21", wiringRoots = listOf(app.toPath()),
        ).use(read)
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
            val self: Action<Unit, Unit> = object : Action<Unit, Unit>() { override suspend fun invoke(input: Unit) = self(input) }
            val selfish = Shop(run = self, close = show())
        """)
        assertThat(wiring.roots()).containsExactlyInAnyOrder(
            "Shop(run=Manage(create=Form))", "Shop(run=Shop(close=Manage(create=Form)))",
        )
    }

    @Test
    fun `a port handed Show is a T-function, wherever the app is wired`() {
        assertThat(shownIn("""
            import com.genovich.components.Show
            fun main() {
                val ask = Show(connection.edit)
                val shop = Shop(run = Manage(create = Form(ask), save = Show(connection.save)::invoke), close = other)
            }
        """)).containsExactlyInAnyOrder("Form.edit", "Manage.save")
    }

    @Test
    fun `Show is followed through helpers, pairs, lambdas and anonymous Actions`() {
        assertThat(shownIn("""
            import com.genovich.components.*
            private fun <I, O> show(): Pair<Action<I, O>, StateFlow<UiState<I, O>?>> {
                val state = MutableStateFlow<UiState<I, O>?>(null)
                return Show(state) to state
            }
            fun tracked(inner: Action<Unit, Unit>, onDone: () -> Unit) = object : Action<Unit, Unit>() {
                override suspend fun invoke(input: Unit) = inner(input).also { onDone() }
            }
            fun main() {
                val (edit, state) = show<Unit, Int>()
                val save = show<Int, Unit>()
                val close = object : Action<Unit, Unit>() {
                    override suspend fun invoke(input: Unit) { Show(connection.close)(input) }
                }
                Shop(run = Manage(create = Form(edit), save = { save.first(it) }), close = tracked(close, { log() }))
            }
        """)).containsExactlyInAnyOrder("Form.edit", "Manage.save", "Shop.close")
    }

    @Test
    fun `only the library's Show counts, by its import, its full name or an alias`() {
        assertThat(shownIn("""
            import other.Show
            val shop = Shop(run = Show(a), close = com.genovich.components.Show(b))
        """)).containsExactly("Shop.close")
        assertThat(shownIn("""
            import com.genovich.components.Show as Ask
            val shop = Shop(run = Ask(a), close = Show(b))
        """)).containsExactly("Shop.run")
    }

    @Test
    fun `a port that runs a flow isn't a T-function, though its type says so`() {
        val paired = """
            import com.genovich.components.Action
            import com.genovich.components.UiState
            import kotlinx.coroutines.flow.StateFlow
            fun Shop(run: Pair<Action<Unit, Unit>, StateFlow<UiState<Unit, Unit>?>>, close: Pair<Action<Unit, Unit>, StateFlow<UiState<Unit, Unit>?>>) =
                Shop(run.first, close.first)
        """.trimIndent()
        assertThat(shownIn("val shop = Shop(run = Manage(create, save) to state, close = unknown())", paired))
            .describedAs("nothing is known of `close` but its type").containsExactly("Shop.close")
        assertThat(shownIn("""
            import com.genovich.components.Show
            val one = Shop(run = Manage(create, save) to state, close = unknown())
            val two = Shop(run = Show(asked) to asked, close = unknown())
        """, paired)).describedAs("a T-function in one place").containsExactlyInAnyOrder("Shop.run", "Shop.close")
    }

    @Test
    fun `the graph JSON carries it, and leaves the key out without any`() {
        val wired = FlowGraph.WiredFlow("Shop", "main.kt", 3, mapOf("run" to 1), mapOf("run" to "remember"))
        assertThat(GraphJson.write(FlowGraph(emptyList(), wiring = listOf(wired)), pretty = false))
            .contains(""""wiring":[{"definition":"Shop","file":"main.kt","line":3,"ports":{"run":1},"via":{"run":"remember"}}]""")
        assertThat(GraphJson.write(FlowGraph(emptyList()))).doesNotContain("wiring")
    }
}
