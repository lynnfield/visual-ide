package com.genovich.visualide

import com.genovich.visualide.actions.Action
import com.genovich.visualide.actions.ActionDefinition
import com.genovich.visualide.actions.ActionLayout
import com.genovich.visualide.actions.Branch
import com.genovich.visualide.actions.Construct
import com.genovich.visualide.actions.Passing
import com.genovich.visualide.actions.Project
import com.genovich.visualide.actions.Ref
import com.genovich.visualide.actions.Show
import com.genovich.visualide.actions.StateLoop
import com.genovich.visualide.actions.Tuple
import com.genovich.visualide.analysis.DeclaredTypes
import com.genovich.visualide.graph.FlowGraph
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

/** M4: a class's own declared types replace `Input`, `T1`…`Tn` in generation and the graph. */
@OptIn(kotlin.uuid.ExperimentalUuidApi::class)
class DeclaredTypesTest {

    private fun finishTurn(vararg tail: ActionLayout) = Passing(listOf(Action("showResult")) + tail)

    private val body = StateLoop(
        UPDATE_LOOP_UNTIL,
        Passing(
            listOf(
                Action("askGuess"),
                Tuple(Ref("state"), Ref("step1")),
                Action("compare"),
                Branch(
                    listOf(
                        Branch.Case("specimen.TooLow", finishTurn(Ref("state"), Construct(UPDATE_LOOP_UNTIL.again))),
                        Branch.Case("specimen.TooHigh", finishTurn(Ref("state"), Construct(UPDATE_LOOP_UNTIL.again))),
                        Branch.Case("specimen.Correct", finishTurn(Construct(UPDATE_LOOP_UNTIL.exit))),
                    ),
                ),
            ),
        ),
    )

    /** GuessGame written with its real types, as the adapters read it. */
    private val concrete = ActionDefinition(
        name = "GuessGame",
        body = body,
        portDefaults = mapOf("askGuess" to Show, "showResult" to Show),
        declaredTypes = DeclaredTypes(
            typeParameters = emptyList(),
            inputType = "kotlin.Int",
            outputType = "kotlin.Unit",
            ports = linkedMapOf(
                "askGuess" to ("kotlin.Int" to "kotlin.Int"),
                "compare" to ("kotlin.Pair<kotlin.Int, kotlin.Int>" to "specimen.Comparison"),
                "showResult" to ("specimen.Comparison" to "kotlin.Unit"),
            ),
        ),
    )

    @Test
    fun `signature takes the declared types and mints no variables`() {
        val signature = concrete.signature()
        assertThat(signature.typeParameters).isEmpty()
        assertThat(signature.inputType).isEqualTo("kotlin.Int")
        assertThat(signature.outputType).isEqualTo("kotlin.Unit")
        assertThat(signature.ports.keys).containsExactly("askGuess", "compare", "showResult")
        assertThat(signature.ports.getValue("compare"))
            .isEqualTo("kotlin.Pair<kotlin.Int, kotlin.Int>" to "specimen.Comparison")
    }

    @Test
    fun `generated files carry the real types and no type parameter lists`() {
        val function = concrete.generate()
        assertThat(function).contains("class `GuessGame`(")
        assertThat(function).contains("val `compare`: com.genovich.components.Action<kotlin.Pair<kotlin.Int, kotlin.Int>, specimen.Comparison>")
        assertThat(function).contains(") : com.genovich.components.Action<kotlin.Int, kotlin.Unit>() {")
        assertThat(function).contains("invoke(input: kotlin.Int): kotlin.Unit =")

        assertThat(concrete.generateAssembly()).isEqualTo(
            """
            fun `GuessGameAssembly`(
                `uiStateFlow`: `GuessGameUiStateFlow` = `GuessGameUiStateFlow`(),
                `askGuess`: com.genovich.components.Action<kotlin.Int, kotlin.Int> = com.genovich.components.Show(`uiStateFlow`.`askGuessFlow`),
                `compare`: com.genovich.components.Action<kotlin.Pair<kotlin.Int, kotlin.Int>, specimen.Comparison>,
                `showResult`: com.genovich.components.Action<specimen.Comparison, kotlin.Unit> = com.genovich.components.Show(`uiStateFlow`.`showResultFlow`),
            ): `GuessGame` =
                `GuessGame`(
                    `askGuess` = `askGuess`,
                    `compare` = `compare`,
                    `showResult` = `showResult`,
                )
            """.trimIndent(),
        )

        val uiStateFlow = concrete.generateUiStateFlow()!!
        assertThat(uiStateFlow).startsWith("class `GuessGameUiStateFlow` {\n")
        assertThat(uiStateFlow).contains("sealed interface Screen {")
        assertThat(uiStateFlow).contains("data class `AskGuess`(val state: kotlinx.coroutines.flow.StateFlow<com.genovich.components.UiState<kotlin.Int, kotlin.Int>>) : Screen\n")
        assertThat(uiStateFlow).contains("val screen: kotlinx.coroutines.flow.StateFlow<Screen?> =")
    }

    @Test
    fun `a port the class leaves undeclared still gets a variable that doesn't clash`() {
        val partial = concrete.copy(
            declaredTypes = concrete.declaredTypes!!.copy(
                typeParameters = listOf("T1"),
                ports = linkedMapOf("askGuess" to ("kotlin.Int" to "T1")),
            ),
        )
        val signature = partial.signature()
        assertThat(signature.typeParameters).containsExactly("T1", "T2", "T3")
        assertThat(signature.ports.getValue("askGuess")).isEqualTo("kotlin.Int" to "T1")
        assertThat(signature.ports.getValue("compare")).isEqualTo("kotlin.Pair<kotlin.Int, T1>" to "T2")
        assertThat(signature.ports.getValue("showResult")).isEqualTo("T2" to "T3")
    }

    @Test
    fun `ui state flow keeps only the type parameters its T-functions use, nested ones too`() {
        val generic = concrete.copy(
            declaredTypes = DeclaredTypes(
                typeParameters = listOf("A", "B", "C"),
                inputType = "A",
                outputType = "kotlin.Unit",
                ports = linkedMapOf(
                    "askGuess" to ("A" to "kotlin.collections.List<B>"),
                    "compare" to ("kotlin.Pair<A, kotlin.collections.List<B>>" to "C"),
                    "showResult" to ("C" to "kotlin.Unit"),
                ),
            ),
        )
        assertThat(generic.generateUiStateFlow()).startsWith("class `GuessGameUiStateFlow`<A, B, C> {")
        val onlyAsk = generic.copy(portDefaults = mapOf("askGuess" to Show))
        assertThat(onlyAsk.generateUiStateFlow()).startsWith("class `GuessGameUiStateFlow`<A, B> {")
    }

    @Test
    fun `a property read inside the body adds no type parameter to the declared class`() {
        val afterMiss = ActionDefinition(
            name = "AfterMiss",
            body = Passing(listOf(Action("countMiss"), Project("round"))),
            portDefaults = emptyMap(),
            declaredTypes = DeclaredTypes(
                typeParameters = emptyList(),
                inputType = "game.Round",
                outputType = "game.Round",
                ports = linkedMapOf("countMiss" to ("game.Round" to "game.Miss")),
            ),
        )
        assertThat(afterMiss.signature().typeParameters).isEmpty()
        assertThat(afterMiss.generate()).contains("class `AfterMiss`(")
        assertThat(afterMiss.generateAssembly())
            .startsWith("fun `AfterMissAssembly`(")
            .contains("): `AfterMiss` =")
    }

    @Test
    fun `without declared types nothing changes`() {
        val inferred = concrete.copy(declaredTypes = null).signature()
        assertThat(inferred.typeParameters).containsExactly("Input", "T1", "T2", "T3")
        assertThat(inferred.inputType).isEqualTo("Input")
        assertThat(inferred.ports.getValue("compare")).isEqualTo("kotlin.Pair<Input, T1>" to "T2")
    }

    @Test
    fun `every graph node says what flows in and out`() {
        val graph = FlowGraph.definitionOf(concrete)
        val nodes = graph.nodes.associateBy { it.id }
        assertThat(graph.inputType).isEqualTo("kotlin.Int")
        assertThat(graph.typeParameters).isEmpty()
        assertThat(graph.ports.first { it.name == "compare" }.outputType).isEqualTo("specimen.Comparison")

        fun io(id: String) = nodes.getValue(id).attrs.let { it["inputType"] to it["outputType"] }
        assertThat(io("0")).isEqualTo("kotlin.Int" to "kotlin.Unit") // the loop: secret in, Unit out
        assertThat(io("0.0.0")).isEqualTo("kotlin.Int" to "kotlin.Int") // askGuess
        assertThat(io("0.0.1")).isEqualTo("kotlin.Int" to "kotlin.Pair<kotlin.Int, kotlin.Int>") // state.to(step1)
        assertThat(io("0.0.2")).isEqualTo("kotlin.Pair<kotlin.Int, kotlin.Int>" to "specimen.Comparison") // compare
        assertThat(io("0.0.3.2.0")).isEqualTo("specimen.Comparison" to "kotlin.Unit") // showResult on Correct
        assertThat(graph.nodes).allSatisfy { node -> assertThat(node.attrs).containsKeys("inputType", "outputType") }
    }

    @Test
    fun `a port after a property read shows the type it declares`() {
        val graph = FlowGraph.definitionOf(
            ActionDefinition(
                name = "AskAgain",
                body = Passing(listOf(Project("secret"), Action("askGuess"))),
                portDefaults = emptyMap(),
                declaredTypes = DeclaredTypes(
                    typeParameters = emptyList(),
                    inputType = "game.Round",
                    outputType = "kotlin.Int",
                    ports = linkedMapOf("askGuess" to ("kotlin.Int" to "kotlin.Int")),
                ),
            ),
        )
        val askGuess = graph.nodes.single { it.attrs["port"] == "askGuess" }
        assertThat(askGuess.attrs["inputType"]).isEqualTo("kotlin.Int")
    }
}
