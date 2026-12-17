package specimen

import com.genovich.components.Action
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Records the scripted player's win (50, 25, 42) through the generated `GuessGameRecording` and
 * checks it against `journals/win.journal.json`, the journal the engine's `trace_run` tests read.
 * After an intended change, copy `build/visual-ide/journals/win.journal.json` over it.
 */
class GuessGameRecordingTest {

    @Test
    fun recordsTheScriptedWin() = runBlocking {
        val ui = GuessGameUiStateFlow()
        val journal = RunJournal("specimen.GuessGame")
        val game = GuessGameRecording(
            journal = journal,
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
        val player = launch {
            launch { ui.askGuessFlow.filterNotNull().collect { it.action(guesses.removeFirst()) } }
            launch { ui.showResultFlow.filterNotNull().collect { it.action(Unit) } }
        }
        withTimeout(5_000) { game(42) }
        player.cancel()

        // Also written under build/, so CI (and a person) can diff it or copy it over after an intended change.
        journal.writeTo(File("build/visual-ide/journals/win.journal.json"))
        assertEquals(File("journals/win.journal.json").readText(), journal.toJson())
    }
}
