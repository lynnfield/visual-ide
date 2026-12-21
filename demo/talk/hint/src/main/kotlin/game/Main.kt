package game

import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/** The outside world, played by a terminal: it answers the game's T-functions. */
fun main() = runBlocking {
    val ui = GuessGameUiStateFlow()
    val hints = AfterMissUiStateFlow()
    val game = GuessGameAssembly(
        uiStateFlow = ui,
        compare = Compare(),
        afterMiss = AfterMissAssembly(uiStateFlow = hints, countMiss = CountMiss()),
    )

    val terminal = launch {
        launch {
            ui.askGuessFlow.filterNotNull().collect { request ->
                print("Your guess: ")
                request.action(readln().trim().toInt())
            }
        }
        launch {
            ui.showResultFlow.filterNotNull().collect { request ->
                println("  ${request.input}")
                request.action(Unit)
            }
        }
        launch {
            hints.showHintFlow.filterNotNull().collect { request ->
                val secret = request.input.round.secret
                println("  Hint: the number is ${if (secret % 2 == 0) "even" else "odd"}")
                request.action(Unit)
            }
        }
    }

    game(Round(secret = 42))
    terminal.cancel()
}
