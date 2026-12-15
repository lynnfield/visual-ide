package com.genovich.visualide

import com.genovich.visualide.actions.Action
import com.genovich.visualide.actions.ActionDefinition
import com.genovich.visualide.actions.Branch
import com.genovich.visualide.actions.Construct
import com.genovich.visualide.actions.Passing
import com.genovich.visualide.actions.Ref
import com.genovich.visualide.actions.Show
import com.genovich.visualide.actions.StateLoop
import com.genovich.visualide.actions.Tuple
import com.genovich.visualide.graph.FlowGraph
import com.genovich.visualide.graph.GraphJson
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

@OptIn(kotlin.uuid.ExperimentalUuidApi::class)
class FlowGraphTest {

    private fun finishTurn(vararg tail: com.genovich.visualide.actions.ActionLayout) =
        Passing(listOf(Action("showResult")) + tail)

    /** GuessGame as the engine parses it from demo/GuessGameDemo. */
    private val guessGame = ActionDefinition(
        name = "GuessGame",
        body = StateLoop(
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
        ),
        portDefaults = mapOf("askGuess" to Show, "showResult" to Show),
    )

    private val graph = FlowGraph.definitionOf(guessGame, "GuessGame.kt")
    private val nodes = graph.nodes.associateBy { it.id }

    @Test
    fun `nodes are a compound tree with structural ids`() {
        assertThat(graph.root).isEqualTo("0")
        assertThat(nodes.getValue("0").kind).isEqualTo("StateLoop")
        assertThat(nodes.getValue("0.0").children).containsExactly("0.0.0", "0.0.1", "0.0.2", "0.0.3")
        assertThat(nodes.getValue("0.0.3").kind).isEqualTo("Branch")
        assertThat(nodes.getValue("0.0.3.2").slot).isEqualTo("case specimen.Correct")
        graph.nodes.filter { it.parent != null }.forEach { node ->
            assertThat(nodes.getValue(node.parent!!).children).contains(node.id)
        }
    }

    @Test
    fun `T-function ports and their calls are marked`() {
        assertThat(graph.ports.filter { it.tFunction }.map { it.name }).containsExactly("askGuess", "showResult")
        assertThat(nodes.getValue("0.0.0").attrs["tFunction"]).isEqualTo("true")
        assertThat(nodes.getValue("0.0.2").attrs["tFunction"]).isEqualTo("false")
    }

    @Test
    fun `refs point at what binds them, steps flow in order`() {
        // `state.to(step1)`: state is the loop's, step1 is the askGuess call.
        assertThat(graph.edges).contains(
            FlowGraph.Edge("0", "0.0.1.0", "value", "state"),
            FlowGraph.Edge("0.0.0", "0.0.1.1", "value", "step1"),
            FlowGraph.Edge("0.0.0", "0.0.1", "flow"),
            FlowGraph.Edge("0.0.2", "0.0.3", "flow"),
        )
    }

    @Test
    fun `loop constructs know whether they loop again or exit`() {
        assertThat(nodes.getValue("0.0.3.0.2").attrs["role"]).isEqualTo("again")
        assertThat(nodes.getValue("0.0.3.2.1").attrs["role"]).isEqualTo("exit")
    }

    @Test
    fun `json is HTML-safe and carries the generated code`() {
        val json = GraphJson.write(FlowGraph(listOf(graph)))
        assertThat(json).startsWith("{\n  \"format\": \"visual-ide.graph\"")
        assertThat(json).doesNotContain("<").contains("\\u003c")
        assertThat(graph.code.keys).containsExactly("function", "assembly", "uiStateFlow")
    }
}
