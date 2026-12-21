package game

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class GuessGameTest {

    /** A scripted player answers the T-functions, and the run is recorded under build/. */
    @Test
    fun `a player can win`() = runBlocking {
        assertEquals(0, hintsShownFor(listOf(50, 25, 42)))
    }

    @Test
    fun `the third wrong guess earns one hint`() = runBlocking {
        assertEquals(1, hintsShownFor(listOf(50, 25, 30, 40, 42), run = "hint"))
    }

    private suspend fun hintsShownFor(script: List<Int>, run: String = "win"): Int = coroutineScope {
        val ui = GuessGameUiStateFlow()
        val hints = AfterMissUiStateFlow()
        val journal = RunJournal("game.GuessGame")
        val game = GuessGameRecording(
            journal = journal,
            uiStateFlow = ui,
            compare = Compare(),
            afterMiss = AfterMissAssembly(uiStateFlow = hints, countMiss = CountMiss()),
        )
        val guesses = ArrayDeque(script)
        var shown = 0

        val player = launch {
            launch { ui.askGuessFlow.filterNotNull().collect { it.action(guesses.removeFirst()) } }
            launch { ui.showResultFlow.filterNotNull().collect { it.action(Unit) } }
            launch { hints.showHintFlow.filterNotNull().collect { shown++; it.action(Unit) } }
        }
        try {
            withTimeout(5_000) { game(Round(secret = 42)) }
        } finally {
            journal.writeTo(File("build/visual-ide/journals/$run.journal.json"))
        }
        player.cancel()
        shown
    }
}
