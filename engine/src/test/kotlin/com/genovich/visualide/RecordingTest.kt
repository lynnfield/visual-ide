package com.genovich.visualide

import com.genovich.visualide.run.Recording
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
}
