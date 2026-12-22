package game

import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/** The outside world, played by a terminal: it answers the game's T-functions. */
fun main() = runBlocking {
    val ui = GuessGameUiStateFlow()
    val game = GuessGameAssembly(uiStateFlow = ui, compare = Compare())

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
    }

    game(42)
    terminal.cancel()
}
