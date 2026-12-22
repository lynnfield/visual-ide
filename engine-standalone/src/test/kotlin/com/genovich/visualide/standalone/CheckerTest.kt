package com.genovich.visualide.standalone

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.entry
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.ClassRule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The edit hook's check (M3): GuessGame as generated is clean; GuessGame as an agent writes it
 * freely gets a line-anchored problem per grammar point; and code that parses but would mean
 * something else (infix `to`, a step reading a value other than the previous one) is flagged.
 */
class CheckerTest {

    companion object {
        @ClassRule
        @JvmField
        val temporary = TemporaryFolder()

        private lateinit var project: StandaloneProject
        private lateinit var report: Checker.Report
        private lateinit var specimens: File

        /** GuessGame written freely: the seven points of docs/spike-headless-parse.md. */
        private val agentNatural = """
            package specimen

            import com.genovich.components.Action
            import com.genovich.components.OneOf
            import com.genovich.components.updateLoopUntil

            class AgentNatural<Input, T1, T3>(
                val askGuess: Action<Input, T1>,
                val compare: Action<Pair<Input, T1>, Comparison>,
                val showResult: Action<Comparison, T3>,
            ) : Action<Input, T3>() {
                override suspend operator fun invoke(input: Input): T3 =
                    updateLoopUntil(input) { secret ->
                        val guess = askGuess(secret)
                        val comparison = compare(secret to guess)
                        val shown = showResult(comparison)
                        when (comparison) {
                            TooLow, TooHigh -> OneOf.First(secret)
                            Correct -> OneOf.Second(shown)
                        }
                    }
            }
        """.trimIndent()

        /** Canonical but for one infix `to`: it used to parse, as `Ref("to")`. */
        private val infixTo = """
            package specimen

            import com.genovich.components.Action
            import com.genovich.components.OneOf
            import com.genovich.components.updateLoopUntil

            class InfixTo<Input, T1, T2, T3>(
                val askGuess: Action<Input, T1>,
                val compare: Action<Pair<Input, T1>, T2>,
                val showResult: Action<T2, T3>,
            ) : Action<Input, T3>() {
                override suspend operator fun invoke(input: Input): T3 =
                    updateLoopUntil(input) { state ->
                        run {
                            val step1 = askGuess(state)
                            val step2 = state to step1
                            val step3 = compare(step2)
                            val step4 = showResult(step3)
                            val step5 = OneOf.Second(step4)
                            step5
                        }
                    }
            }
        """.trimIndent()

        /** Parses, but `compare` would read `step2` on the diagram, not `step1`. */
        private val skippedInput = """
            package specimen

            import com.genovich.components.Action
            import com.genovich.components.OneOf
            import com.genovich.components.updateLoopUntil

            class SkippedInput<Input, T1, T2, T3>(
                val askGuess: Action<Input, T1>,
                val compare: Action<T1, T2>,
                val showResult: Action<T2, T3>,
            ) : Action<Input, T3>() {
                override suspend operator fun invoke(input: Input): T3 =
                    updateLoopUntil(input) { state ->
                        run {
                            val step1 = askGuess(state)
                            val step2 = state
                            val step3 = compare(step1)
                            val step4 = showResult(step3)
                            val step5 = OneOf.Second(step4)
                            step5
                        }
                    }
            }
        """.trimIndent()

        /** A constant argument after other steps (JetNews's `ThenRemember`): a `Literal` step, nothing skipped. */
        private val constantArgument = """
            package specimen

            import com.genovich.components.Action

            class ConstantArgument<Input, T1>(
                val askGuess: Action<Input, T1>,
                val tick: Action<Unit, Unit>,
            ) : Action<Input, T1>() {
                override suspend operator fun invoke(input: Input): T1 =
                    run {
                        val step1 = askGuess(input)
                        val step2 = tick(Unit)
                        val step3 = step1
                        step3
                    }
            }
        """.trimIndent()

        /** `invoke` of a `Unit` flow: a block of one call, no `return`. It used to read as an empty flow. */
        private val unitBlock = """
            package specimen

            import com.genovich.components.Action

            class UnitBlock<Input>(val accept: Action<Input, Unit>) : Action<Input, Unit>() {
                override suspend operator fun invoke(input: Input) {
                    accept(input)
                }
            }

            class UnreadUnitBlock(val accept: Action<Int, Unit>) : Action<Int, Unit>() {
                override suspend operator fun invoke(input: Int) {
                    while (true) accept(input)
                }
            }
        """.trimIndent()

        /** `Action`'s parent through an alias of the project's own, and ports that aren't `Action`s. */
        private val actionBase = """
            package specimen.aliased

            import com.genovich.components.ActionBase

            typealias Action1<T, U> = ActionBase<T, U>
            fun interface Load<out T> {
                suspend operator fun invoke(): T
            }
        """.trimIndent()

        /** Nothing here names the library: the alias does. */
        private val aliasedFlows = """
            package specimen.aliased

            class Pick(val load: suspend () -> List<Int>, val select: Action1<List<Int>, Int>, val save: suspend (Int) -> Unit) : Action1<Unit, Unit> {
                override suspend fun invoke(input: Unit) {
                    val items = load()
                    val item = select(items)
                    save(item)
                }
            }

            class Reload(val load: Load<Int>, val show: Action1<Int, Unit>) : Action1<Unit, Unit> {
                override suspend fun invoke(input: Unit) = show(load())
            }

            class Remove(val select: Action1<List<Int>, Int>, val remove: suspend (List<Int>, Int) -> List<Int>) : Action1<List<Int>, List<Int>> {
                override suspend fun invoke(input: List<Int>): List<Int> {
                    val item = select(input)
                    return remove(input, item)
                }
            }

            class Shorten(val length: Int) : Action1<String, String> {
                override suspend fun invoke(input: String): String = input.take(length)
            }

            class Convert(val parse: suspend (String) -> Int) : suspend (String) -> Int {
                override suspend fun invoke(input: String): Int = parse(input.trim()) + 1
            }
        """.trimIndent()

        /** An edit form: every branch replaces one field. Screens are wired by hand, in pairs. */
        private val editForm = """
            package specimen.form

            import com.genovich.components.Action
            import com.genovich.components.UiState
            import com.genovich.components.parallel
            import kotlinx.coroutines.flow.StateFlow

            data class Form(val link: String, val name: String, val error: String? = null)
            typealias EditState = UiState<String, String>
            class NameScreens(val edit: EditState)

            class EditForm(
                val editLink: Action<String, String>,
                val editName: Action<String, String>,
                val save: Action<Form, Form>,
            ) : Action<Form, Form>() {
                override suspend fun invoke(input: Form): Form {
                    val step1 = parallel(
                        input,
                        { form -> form.copy(link = editLink(form.link), error = null) },
                        { form -> form.copy(name = editName(form.name)) },
                    )
                    val saved = save(step1)
                    return input.copy(link = saved.link)
                }
            }

            fun EditForm(
                editLink: Pair<Action<String, String>, StateFlow<EditState?>>,
                editName: Pair<Action<String, String>, StateFlow<NameScreens?>>,
                save: Action<Form, Form>,
            ): Pair<EditForm, StateFlow<EditState?>> = EditForm(editLink.first, editName.first, save) to editLink.second

            class Positional(val save: Action<Form, Form>) : Action<Form, Form>() {
                override suspend fun invoke(input: Form): Form = save(input.copy("x"))
            }
        """.trimIndent()

        @BeforeClass
        @JvmStatic
        fun open() {
            specimens = temporary.newFolder("specimens")
            File(specimens, "AgentNatural.kt").writeText(agentNatural)
            File(specimens, "InfixTo.kt").writeText(infixTo)
            File(specimens, "SkippedInput.kt").writeText(skippedInput)
            File(specimens, "ConstantArgument.kt").writeText(constantArgument)
            File(specimens, "UnitBlock.kt").writeText(unitBlock)
            File(specimens, "ActionBase.kt").writeText(actionBase)
            File(specimens, "AliasedFlows.kt").writeText(aliasedFlows)
            File(specimens, "EditForm.kt").writeText(editForm)
            // Not functions-based (no com.genovich.components), like an Activity that wires the assembly.
            File(specimens, "Wiring.kt").writeText("package specimen\n\nfun wiring(): Int = notThere()\n")
            val repoRoot = GuessGameHeadlessTest.repoRoot
            project = StandaloneProject.open(
                sourceRoots = listOf(
                    File(repoRoot, "demo/GuessGameDemo/src/main/kotlin"),
                    File(repoRoot, "annotations/src/main/kotlin"),
                    specimens,
                ).map(File::toPath),
                classpath = GuessGameHeadlessTest.componentsLibrary(),
                jvmTarget = "21",
            )
            report = Checker.check(project, repoRoot.toPath())
        }

        @AfterClass
        @JvmStatic
        fun close() = project.close()

        private fun problemsIn(name: String) =
            report.problems.filter { it.path.fileName.toString() == name }.map { "${it.line}:${it.column} ${it.message}" }
    }

    @Test
    fun `GuessGame as generated has no problems`() {
        val demo = report.problems.filter { "GuessGameDemo" in it.path.toString() }
        assertThat(demo).isEmpty()
        val guessGame = report.definitions.single { it.name == "GuessGame" }
        assertThat(guessGame.parsed).isTrue()
        assertThat(guessGame.tFunctions).containsExactlyInAnyOrder("askGuess", "showResult")
        assertThat(guessGame.outline).startsWith("body: StateLoop updateLoopUntil\n  step: Passing")
    }

    @Test
    fun `specimens compile, so every problem is a shape problem`() {
        assertThat(report.problems.filter { it.kind == Checker.Kind.COMPILER }).isEmpty()
    }

    @Test
    fun `a class extending ActionBase through an alias is a flow, a suspend function type is not`() {
        val aliased = report.definitions.filter { it.path.fileName.toString() == "AliasedFlows.kt" }
        assertThat(aliased.map { it.name }).containsExactly("Pick", "Reload", "Remove", "Shorten")
        assertThat(aliased.filter { it.leaf }.map { it.name }).containsExactly("Shorten")
        // The interface the ports use is not a flow of its own.
        assertThat(report.definitions.map { it.name }).doesNotContain("Load")
    }

    @Test
    fun `ports are Actions, suspend functions and anything with a suspend invoke`() {
        val pick = report.definitions.single { it.name == "Pick" }
        assertThat(pick.ports).containsExactly(
            entry("load", "kotlin.Unit" to "kotlin.collections.List<kotlin.Int>"),
            entry("select", "kotlin.collections.List<kotlin.Int>" to "kotlin.Int"),
            entry("save", "kotlin.Int" to "kotlin.Unit"),
        )
        assertThat(pick.outline).isEqualTo("body: Passing sequence\n  step 1: Passing sequence\n    step 1: Literal Unit\n    step 2: Action load\n  step 2: Action select\n  step 3: Action save")
        val reload = report.definitions.single { it.name == "Reload" }
        assertThat(reload.ports).containsEntry("load", "kotlin.Unit" to "kotlin.Int")
        assertThat(reload.outline).isEqualTo("body: Passing sequence\n  step 1: Literal Unit\n  step 2: Action load\n  step 3: Action show")
    }

    @Test
    fun `a copy shows its source and each replaced field`() {
        val form = report.definitions.single { it.name == "EditForm" }
        assertThat(form.outline).isEqualTo(
            """
            body: Passing sequence
              step 1: Race parallel
                branch 1: Copy copy link, error
                  source: Ref form
                  link: Passing sequence
                    step 1: Project .link
                    step 2: Action editLink
                  error: Literal null
                branch 2: Copy copy name
                  source: Ref form
                  name: Passing sequence
                    step 1: Project .name
                    step 2: Action editName
              step 2: Action save
              step 3: Copy copy link
                source: Ref input
                link: Project .link
            """.trimIndent(),
        )
    }

    @Test
    fun `a port paired with a flow of UiState is a T-function, one paired with other screens isn't`() {
        assertThat(report.definitions.single { it.name == "EditForm" }.tFunctions).containsExactly("editLink")
    }

    @Test
    fun `code generated for a form reads back the same and compiles`() {
        val definition = project.definitions().single { it.definition.name == "EditForm" }.definition
        val sources = temporary.newFolder("generated")
        File(sources, "Form.kt").writeText("package specimen.form\n\ndata class Form(val link: String, val name: String, val error: String? = null)\n")
        File(sources, "EditForm.kt").writeText("package specimen.form\n\n" + definition.generate())
        // Recorded through the constructor, which takes both ports and no uiStateFlow.
        File(sources, "RunJournal.kt").writeText("package specimen.form\n\n" + com.genovich.visualide.run.Recording.journalSource())
        File(sources, "EditFormRecording.kt")
            .writeText("package specimen.form\n\n" + com.genovich.visualide.run.Recording.generate(definition, "specimen.form", constructor = true))
        val annotations = File(GuessGameHeadlessTest.repoRoot, "annotations/src/main/kotlin").toPath()
        StandaloneProject.open(listOf(sources.toPath(), annotations), GuessGameHeadlessTest.componentsLibrary(), jvmTarget = "21").use { generated ->
            generated.files.forEach { assertThat(generated.compilerErrors(it)).describedAs(it.text).isEmpty() }
            val again = generated.definitions().single { it.definition.name == "EditForm" }
            assertThat(again.bodyError).isNull()
            assertThat(again.definition.generate()).isEqualTo(definition.generate())
        }
    }

    @Test
    fun `a copy with an unnamed field is refused`() {
        assertThat(report.definitions.single { it.name == "Positional" }.parsed).isFalse()
    }

    @Test
    fun `a port called with two inputs is refused, not read with one dropped`() {
        assertThat(report.definitions.single { it.name == "Remove" }.parsed).isFalse()
        assertThat(problemsIn("AliasedFlows.kt")).contains(
            "18:16 `remove` is called with 2 inputs, but a port takes one, so the flow can't show the others. Give it one input class.",
        )
    }

    @Test
    fun `compiler errors are reported in a file that only names the library's alias`() {
        val sources = temporary.newFolder("broken")
        File(sources, "ActionBase.kt").writeText(actionBase)
        File(sources, "Broken.kt").writeText(
            """
            package specimen.aliased

            class Broken(val show: Action1<Int, Unit>) : Action1<Int, Unit> {
                override suspend fun invoke(input: Int) = show(missing)
            }
            """.trimIndent(),
        )
        StandaloneProject.open(listOf(sources.toPath()), GuessGameHeadlessTest.componentsLibrary(), jvmTarget = "21").use { broken ->
            val compiler = Checker.check(broken, sources.toPath()).problems.filter { it.kind == Checker.Kind.COMPILER }
            assertThat(compiler.map { it.message }).containsExactly("Unresolved reference 'missing'. [UNRESOLVED_REFERENCE]")
        }
    }

    @Test
    fun `freely written GuessGame gets one anchored hint per grammar point`() {
        // Since M6 the engine reads a loop parameter named freely, a block of steps and an unbound
        // `when (x)`: what is left is the infix `to` and the arms that aren't `is` checks. The pair,
        // a port call's argument, is where the parse stops: it no longer reads as "the value flowing in".
        assertThat(problemsIn("AgentNatural.kt")).containsExactly(
            "15:38 AgentNatural.invoke doesn't match the functions-based shape at `secret to guess`: no node parser accepts it.",
            "15:38 write the pair as a dot call, `secret.to(guess)`, not infix `to`.",
            "18:17 one `is Case ->` check per arm (one sealed case each), not `TooLow, TooHigh`.",
            "19:17 one `is Case ->` check per arm (one sealed case each), not `Correct`.",
        )
    }

    @Test
    fun `infix to no longer parses as a reference`() {
        assertThat(report.definitions.single { it.name == "InfixTo" }.parsed).isFalse()
        assertThat(problemsIn("InfixTo.kt")).contains(
            "16:29 write the pair as a dot call, `state.to(step1)`, not infix `to`.",
        )
    }

    @Test
    fun `a step reading anything but the previous value is flagged`() {
        assertThat(report.definitions.single { it.name == "SkippedInput" }.parsed).isTrue()
        assertThat(problemsIn("SkippedInput.kt")).containsExactly(
            "17:37 this step reads `step2` (the previous step's value), not `step1`: each step takes the value before it. " +
                "To pass `step1`, re-read it as a step of its own just before this one (`val stepN = step1`).",
        )
    }

    @Test
    fun `a constant argument is not a skipped input`() {
        assertThat(report.definitions.single { it.name == "ConstantArgument" }.parsed).isTrue()
        assertThat(problemsIn("ConstantArgument.kt")).isEmpty()
    }

    @Test
    fun `a block of one call without a return is that call`() {
        val unitBlock = report.definitions.single { it.name == "UnitBlock" }
        assertThat(unitBlock.parsed).isTrue()
        assertThat(unitBlock.outline).isEqualTo("body: Action accept")
        assertThat(report.definitions.single { it.name == "UnreadUnitBlock" }.parsed).isFalse()
        assertThat(problemsIn("UnitBlock.kt")).describedAs("what can't be read is reported, not dropped").containsExactly(
            "13:9 UnreadUnitBlock.invoke doesn't match the functions-based shape at `while (true) accept(input)`: no node parser accepts it.",
        )
    }

    @Test
    fun `an edit is sent back for its own file's problems, not another file's shape problems`() {
        assertThat(report.blocks(null)).isTrue()
        assertThat(report.blocks(File(specimens, "AgentNatural.kt").toPath())).isTrue()
        assertThat(report.blocks(File(GuessGameHeadlessTest.repoRoot, "demo/GuessGameDemo/src/main/kotlin/specimen/GuessGame.kt").toPath())).isFalse()
    }

    @Test
    fun `an edited file is compiled even when it isn't functions-based`() {
        assertThat(problemsIn("Wiring.kt")).describedAs("not edited: not checked").isEmpty()
        val wiring = File(specimens, "Wiring.kt").toPath()
        val edited = Checker.check(project, GuessGameHeadlessTest.repoRoot.toPath(), focus = wiring)
        val problem = edited.problems.single { it.path.fileName.toString() == "Wiring.kt" }
        assertThat(problem.kind).isEqualTo(Checker.Kind.COMPILER)
        assertThat(problem.message).contains("notThere")
        assertThat(edited.blocks(wiring)).isTrue()
    }

    @Test
    fun `the report reads as file, line, column, kind and message`() {
        assertThat(report.format().lines().first()).isEqualTo("11 problems (0 compiler, 11 shape):")
        assertThat(report.format())
            .contains("\n${File(specimens, "AgentNatural.kt").path}:15:38: shape: AgentNatural.invoke doesn't match")
            .doesNotContain("../")
    }
}
