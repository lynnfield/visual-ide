package specimen

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The generated `RunReplay` on the edges `GuessGameWinReplayTest` doesn't reach. */
class RunReplayTest {

    private fun game(replay: RunReplay) = GuessGameAssembly(
        askGuess = replay.port("askGuess"),
        compare = replay.port("compare"),
        showResult = replay.port("showResult"),
    )

    @Test
    fun aRunStoppedWhileWaitingReplaysUpToThere() = runBlocking {
        val replay = RunReplay(
            "specimen.GuessGame",
            listOf(
                RunReplay.Call("askGuess", "42", 50),
                RunReplay.Call("compare", "(42, 50)", TooHigh),
                RunReplay.Call("showResult", "TooHigh", Unit),
                RunReplay.Call("askGuess", "42", null, returned = false),
            ),
        )
        replay.check { game(replay)(42) }
    }

    @Test
    fun aCallTheRecordingDoesNotHaveFails() = runBlocking {
        val replay = RunReplay(
            "specimen.GuessGame",
            listOf(RunReplay.Call("askGuess", "42", 50), RunReplay.Call("compare", "(42, 50)", TooHigh)),
            output = "kotlin.Unit",
        )
        val failure = assertFailsWith<AssertionError> { replay.check { game(replay)(42) } }
        assertTrue("call #2: the code calls `showResult` with TooHigh, but the recording has no more calls" in failure.message!!, failure.message)
    }
}
