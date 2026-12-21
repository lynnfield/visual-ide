package game

import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.test.Test

class GuessGameTest {

    /** A scripted player answers the T-functions, and the run is recorded under build/. */
    @Test
    fun `a player can win`() = runBlocking {
        val ui = GuessGameUiStateFlow()
        val journal = RunJournal("game.GuessGame")
        val game = GuessGameRecording(journal = journal, uiStateFlow = ui, compare = Compare())
        val guesses = ArrayDeque(listOf(50, 25, 42))

        val player = launch {
            launch { ui.askGuessFlow.filterNotNull().collect { it.action(guesses.removeFirst()) } }
            launch { ui.showResultFlow.filterNotNull().collect { it.action(Unit) } }
        }
        try {
            withTimeout(5_000) { game(42) }
        } finally {
            journal.writeTo(File("build/visual-ide/journals/win.journal.json"))
        }
        player.cancel()
    }
}
