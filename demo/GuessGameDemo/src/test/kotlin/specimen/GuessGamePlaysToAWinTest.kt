package specimen

import com.genovich.components.Action
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The first milestone's acceptance check: the GuessGame the plugin generated (GuessGame.kt,
 * GuessGameAssembly.kt, GuessGameUiStateFlow.kt, untouched) runs on the real components 0.2.0
 * library and ends when the player guesses right.
 *
 * The "UI" is a scripted player that watches the generated `screen` projection, answers each
 * `askGuess` T-function with a binary-search guess and acknowledges each `showResult`.
 */
class GuessGamePlaysToAWinTest {

    @Test
    fun playsToAWin() = runBlocking {
        val secret = 42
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

        var low = 1
        var high = 100
        var guess = 0
        val shown = mutableListOf<Comparison>()

        val player = launch {
            ui.screen.collect { screen ->
                when (screen) {
                    is GuessGameUiStateFlow.Screen.AskGuess<*, *, *, *> -> {
                        @Suppress("UNCHECKED_CAST")
                        val request = screen.state.value as com.genovich.components.UiState<Int, Int>
                        guess = (low + high) / 2
                        request.action(guess)
                    }

                    is GuessGameUiStateFlow.Screen.ShowResult<*, *, *, *> -> {
                        @Suppress("UNCHECKED_CAST")
                        val request = screen.state.value as com.genovich.components.UiState<Comparison, Unit>
                        val result = request.input
                        shown += result
                        when (result) {
                            TooLow -> low = guess + 1
                            TooHigh -> high = guess - 1
                            Correct -> Unit
                        }
                        request.action(Unit)
                    }

                    null -> Unit
                }
            }
        }

        withTimeout(5_000) { game(secret) }
        player.cancel()

        assertEquals(Correct, shown.last(), "the game ends on the winning guess")
        assertEquals(42, guess)
        println("Won in ${shown.size} guesses: $shown")
    }
}
