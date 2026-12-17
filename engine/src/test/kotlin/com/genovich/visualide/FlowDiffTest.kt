package com.genovich.visualide

import com.genovich.visualide.actions.Action
import com.genovich.visualide.actions.ActionDefinition
import com.genovich.visualide.actions.ActionLayout
import com.genovich.visualide.actions.Branch
import com.genovich.visualide.actions.Construct
import com.genovich.visualide.actions.Passing
import com.genovich.visualide.actions.Ref
import com.genovich.visualide.actions.Show
import com.genovich.visualide.actions.StateLoop
import com.genovich.visualide.actions.Tuple
import com.genovich.visualide.analysis.DeclaredTypes
import com.genovich.visualide.graph.FlowDiff
import com.genovich.visualide.graph.FlowDiff.Status
import com.genovich.visualide.graph.FlowGraph
import com.genovich.visualide.graph.GraphJson
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

@OptIn(kotlin.uuid.ExperimentalUuidApi::class)
class FlowDiffTest {

    private fun finishTurn(vararg tail: ActionLayout) = Passing(listOf(Action("showResult")) + tail)

    private fun guessGame(steps: List<ActionLayout>, correct: ActionLayout = finishTurn(Construct(UPDATE_LOOP_UNTIL.exit))) =
        ActionDefinition(
            name = "GuessGame",
            body = StateLoop(
                UPDATE_LOOP_UNTIL,
                Passing(
                    // listOf: a node is Iterable, so `steps + node` would splice in its descendants.
                    steps + listOf<ActionLayout>(Branch(
                        listOf(
                            Branch.Case("specimen.TooLow", finishTurn(Ref("state"), Construct(UPDATE_LOOP_UNTIL.again))),
                            Branch.Case("specimen.TooHigh", finishTurn(Ref("state"), Construct(UPDATE_LOOP_UNTIL.again))),
                            Branch.Case("specimen.Correct", correct),
                        ),
                    )),
                ),
            ),
            portDefaults = mapOf("askGuess" to Show, "showResult" to Show),
            // Written with real types, as the skill asks: a diff then shows logic changes, not renumbered variables.
            declaredTypes = DeclaredTypes(
                typeParameters = emptyList(),
                inputType = "kotlin.Int",
                outputType = "kotlin.Unit",
                ports = linkedMapOf(
                    "askGuess" to ("kotlin.Int" to "kotlin.Int"),
                    "audit" to ("kotlin.Pair<kotlin.Int, kotlin.Int>" to "kotlin.Pair<kotlin.Int, kotlin.Int>"),
                    "compare" to ("kotlin.Pair<kotlin.Int, kotlin.Int>" to "specimen.Comparison"),
                    "showResult" to ("specimen.Comparison" to "kotlin.Unit"),
                ).filterKeys { port -> port != "audit" || steps.any { it == Action("audit") } },
            ),
        )

    private val base = listOf(Action("askGuess"), Tuple(Ref("state"), Ref("step1")), Action("compare"))
    private fun graph(definition: ActionDefinition) = FlowGraph.of(null, definition to null)

    @Test
    fun `the same flow has no changes`() {
        val diff = FlowDiff.of(graph(guessGame(base)), graph(guessGame(base)))
        assertThat(diff.changed).isFalse()
        assertThat(diff.format("HEAD")).isEqualTo("No change to the flow since HEAD.")
    }

    @Test
    fun `an inserted step is one added node, not a shifted tail`() {
        // A logging step before the comparison: everything after it keeps its content.
        val after = guessGame(listOf(Action("askGuess"), Tuple(Ref("state"), Ref("step1")), Action("audit"), Action("compare")))
        val diff = FlowDiff.of(graph(guessGame(base)), graph(after)).definitions.single()
        assertThat(diff.status).isEqualTo(Status.CHANGED)
        assertThat(diff.ports.map { it.name to it.status }).containsExactly("audit" to Status.ADDED)
        val added = diff.nodes.filter { it.status == Status.ADDED }
        assertThat(added.map { it.id to it.label }).containsExactly("0.0.2" to "audit")
        assertThat(diff.nodes.filter { it.status == Status.REMOVED }).isEmpty()
        // Only the enclosing sequence is touched; compare and the branch below it match as they were.
        assertThat(diff.nodes.filter { it.status == Status.CHANGED }).isEmpty()
    }

    @Test
    fun `a removed step names where it was, and a changed arm is found under its case`() {
        val after = guessGame(base, correct = Passing(listOf(Construct(UPDATE_LOOP_UNTIL.exit))))
        val whole = FlowDiff.of(graph(guessGame(base)), graph(after))
        val diff = whole.definitions.single()
        val removed = diff.nodes.single { it.status == Status.REMOVED }
        assertThat(removed.label).isEqualTo("showResult")
        assertThat(removed.oldId).isEqualTo("0.0.3.2.0")
        assertThat(removed.parent).isEqualTo("0.0.3.2")
        assertThat(whole.format("main")).contains("GuessGame: changed").contains("removed (was 0.0.3.2.0): Action showResult")
    }

    @Test
    fun `ports that become T-functions are changes, and the annotated graph marks boxes`() {
        val before = graph(guessGame(base).copy(portDefaults = mapOf("showResult" to Show)))
        val after = graph(guessGame(base))
        val diff = FlowDiff.of(before, after)
        val port = diff.definitions.single().ports.single()
        assertThat(port.name).isEqualTo("askGuess")
        assertThat(port.status).isEqualTo(Status.CHANGED)
        assertThat(diff.format("HEAD")).contains("port changed: askGuess: kotlin.Int → kotlin.Int  ⇒  kotlin.Int → kotlin.Int [T-function]")

        val annotated = diff.annotate(after).definitions.single()
        assertThat(annotated.nodes.single { it.id == "0.0.0" }.attrs["diff"]).isEqualTo("changed")
        assertThat(GraphJson.write(diff.annotate(after))).contains("\"diff\": {").contains("\"status\": \"changed\"")
        assertThat(GraphJson.write(after)).doesNotContain("\"diff\"")
    }

    @Test
    fun `added and removed definitions`() {
        val other = ActionDefinition(name = "Other", body = Action("x"))
        val diff = FlowDiff.of(graph(guessGame(base)), FlowGraph.of(null, guessGame(base) to null, other to null))
        assertThat(diff.definitions.map { it.name to it.status })
            .containsExactly("GuessGame" to Status.UNCHANGED, "Other" to Status.ADDED)
    }
}
