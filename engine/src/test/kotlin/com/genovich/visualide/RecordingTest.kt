package com.genovich.visualide

import com.genovich.visualide.run.Journal
import com.genovich.visualide.run.Recording
import com.genovich.visualide.run.Replay
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test
import java.io.File

class RecordingTest {

    private val demo = File("../demo/GuessGameDemo/src/test/kotlin/specimen")

    @Test
    fun `the demo's recorder files are what the engine generates`() {
        assertThat("package specimen\n\n" + Recording.generate(GUESS_GAME_TYPED, "specimen"))
            .isEqualTo(File(demo, "GuessGameRecording.kt").readText())
        assertThat("package specimen\n\n" + Recording.journalSource())
            .isEqualTo(File(demo, "RunJournal.kt").readText())
    }

    @Test
    fun `run names come from the journal's file name`() {
        assertThat(Replay.runName("win.journal.json")).isEqualTo("Win")
        assertThat(Replay.runName("cheating-player.journal.json")).isEqualTo("CheatingPlayer")
        assertThat(Replay.runName(".json")).isEqualTo("Recorded")
    }

    @Test
    fun `a value the recorder couldn't write as Kotlin becomes a TODO and is reported`() {
        val opaque = Journal.Value("specimen.Secret", "Secret(x=1)")
        val journal = Journal("specimen.GuessGame", Journal.Value("kotlin.Int", "1", kotlin = "1"), null,
            listOf(Journal.Call("askGuess", Journal.Value("kotlin.Int", "1", kotlin = "1"), opaque)))
        val generated = Replay.generate(GUESS_GAME_TYPED, journal, "Odd")

        assertThat(generated.className).isEqualTo("GuessGameOddReplayTest")
        assertThat(generated.missing).containsExactly("call #0's output")
        assertThat(generated.code).contains("""RunReplay.Call("askGuess", "1", TODO("rebuild call #0's output: Secret(x=1) (specimen.Secret)")),""")
    }
}
