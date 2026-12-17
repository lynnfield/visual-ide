package com.genovich.visualide

import com.genovich.visualide.graph.FlowGraph
import com.genovich.visualide.run.Journal
import com.genovich.visualide.run.Journal.Call
import com.genovich.visualide.run.RunTrace
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class RunTraceTest {

    private val graph = FlowGraph.definitionOf(GUESS_GAME)

    private fun int(n: Int) = Journal.Value("kotlin.Int", "$n", kotlin = "$n")
    private fun pair(a: Int, b: Int) = Journal.Value("kotlin.Pair", "($a, $b)")
    private fun comparison(name: String) =
        Journal.Value("specimen.$name", "specimen.$name@1b2c3d", supertypes = listOf("specimen.Comparison"), kotlin = "specimen.$name")

    private val unit = Journal.Value("kotlin.Unit", "kotlin.Unit", kotlin = "Unit")

    /** One turn: ask, compare against the secret, show. */
    private fun turn(secret: Int, guess: Int, result: String) = listOf(
        Call("askGuess", int(secret), int(guess)),
        Call("compare", pair(secret, guess), comparison(result)),
        Call("showResult", comparison(result), unit),
    )

    private val win = Journal(
        definition = "specimen.GuessGame",
        input = int(42),
        output = unit,
        calls = turn(42, 50, "TooHigh") + turn(42, 25, "TooLow") + turn(42, 42, "Correct"),
    )

    @Test
    fun `a winning run finishes and every call lands on its node`() {
        val trace = RunTrace.of(graph, win)

        assertThat(trace.status).isEqualTo(RunTrace.Status.Finished)
        assertThat(trace.divergence).isNull()
        assertThat(trace.calls.map { it.nodeId }).containsExactly(
            "0.0.0", "0.0.2", "0.0.3.1.0", // too high
            "0.0.0", "0.0.2", "0.0.3.0.0", // too low
            "0.0.0", "0.0.2", "0.0.3.2.0", // correct
        )
        assertThat(trace.calls.filter { it.tFunction }.map { it.port })
            .containsExactly("askGuess", "showResult", "askGuess", "showResult", "askGuess", "showResult")
    }

    @Test
    fun `visits count loop iterations and arms that never ran stay unvisited`() {
        val trace = RunTrace.of(graph, win.copy(calls = turn(42, 50, "TooHigh") + turn(42, 42, "Correct")))

        assertThat(trace.visits["0"]).isEqualTo(1)
        assertThat(trace.visits["0.0"]).isEqualTo(2)
        assertThat(trace.visits["0.0.3.1"]).isEqualTo(1)
        assertThat(trace.visits).doesNotContainKey("0.0.3.0")
        assertThat(trace.visits["0.0.3.2.1"]).isEqualTo(1) // the exit
    }

    @Test
    fun `a run cut while waiting for the player stops at that T-function`() {
        val waiting = Call("askGuess", int(42), output = null)
        val trace = RunTrace.of(graph, win.copy(output = null, calls = turn(42, 50, "TooHigh") + waiting))

        assertThat(trace.status).isEqualTo(RunTrace.Status.Stopped)
        assertThat(trace.stoppedAt).isEqualTo("0.0.0")
        assertThat(trace.calls).hasSize(4)
        assertThat(trace.calls.last().output).isNull()
    }

    @Test
    fun `a different input at a port is a divergence there`() {
        // As if `compare` got the pair the other way round.
        val swapped = win.copy(calls = listOf(Call("askGuess", int(42), int(50)), Call("compare", pair(50, 42), comparison("TooHigh"))))
        val trace = RunTrace.of(graph, swapped)

        assertThat(trace.status).isEqualTo(RunTrace.Status.Diverged)
        assertThat(trace.divergence!!.nodeId).isEqualTo("0.0.2")
        assertThat(trace.divergence!!.callIndex).isEqualTo(1)
        assertThat(trace.divergence!!.reason).contains("(42, 50)").contains("(50, 42)")
    }

    @Test
    fun `a call the flow doesn't make is a divergence`() {
        val trace = RunTrace.of(graph, win.copy(calls = listOf(Call("compare", pair(42, 50), comparison("TooHigh")))))

        assertThat(trace.divergence).isEqualTo(
            RunTrace.Divergence("0.0.0", 0, "the flow calls `askGuess` here, the recording has `compare`"),
        )
    }

    @Test
    fun `a value that is none of the cases reaches the else arm`() {
        val odd = Journal.Value("specimen.Unknown", "Unknown", supertypes = listOf("specimen.Comparison"))
        val trace = RunTrace.of(graph, win.copy(calls = listOf(Call("askGuess", int(42), int(1)), Call("compare", pair(42, 1), odd))))

        assertThat(trace.divergence!!.nodeId).isEqualTo("0.0.3")
        assertThat(trace.divergence!!.reason).contains("else -> TODO")
    }

    @Test
    fun `a finished recording the flow would continue, and the other way round`() {
        val short = RunTrace.of(graph, win.copy(calls = turn(42, 50, "TooHigh")))
        assertThat(short.status).isEqualTo(RunTrace.Status.Diverged)
        assertThat(short.divergence!!.nodeId).isEqualTo("0.0.0")
        assertThat(short.divergence!!.reason).contains("had returned")

        val long = RunTrace.of(graph, win.copy(calls = win.calls + turn(42, 42, "Correct")))
        assertThat(long.divergence).isEqualTo(
            RunTrace.Divergence(null, 9, "the flow returns here, but the recording goes on with 3 more call(s), next `askGuess`"),
        )
    }
}
