package specimen

import com.genovich.components.Action
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The scripted-player pattern the `functions-based` skill teaches (claude-plugin/skills): a test
 * answers each T-function by collecting its flow in the generated `<Name>UiStateFlow` and calling
 * the `UiState`'s callback. Keep it in step with the skill's example.
 */
class GuessGameScriptedPlayerTest {

    @Test
    fun scriptedPlayerWins() = runBlocking {
        val ui = GuessGameUiStateFlow<Int, Int, Comparison, Unit>()
        val game = GuessGameAssembly(
            uiStateFlow = ui,
            compare = Action { (secret, guess) ->
                when {
                    guess < secret -> TooLow
                    guess > secret -> TooHigh
                    else -> Correct
                }
            },
        )
        val guesses = ArrayDeque(listOf(50, 25, 42))
        val shown = mutableListOf<Comparison>()

        val player = launch {
            // askGuess: Action<Int, Int>. The UI gets UiState(input, action); answering = calling action.
            launch { ui.askGuessFlow.filterNotNull().collect { it.action(guesses.removeFirst()) } }
            // showResult: Action<Comparison, Unit>. Record what is shown, then let the flow go on.
            launch { ui.showResultFlow.filterNotNull().collect { shown += it.input; it.action(Unit) } }
        }
        withTimeout(5_000) { game(42) }
        player.cancel()

        assertEquals(listOf(TooHigh, TooLow, Correct), shown)
    }
}
