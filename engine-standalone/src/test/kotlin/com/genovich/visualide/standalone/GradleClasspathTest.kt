package com.genovich.visualide.standalone

import org.assertj.core.api.Assertions.assertThat
import org.junit.Test
import java.io.File

/**
 * The classpath from Gradle, no IDE: the demo project's own wrapper with the injected init script,
 * then a session over what it reported. Slow-ish: it runs the demo's Gradle build.
 */
class GradleClasspathTest {

    private val demo = File(GuessGameHeadlessTest.repoRoot, "demo/GuessGameDemo")

    @Test
    fun readsTheDemoProjectsClasspathAndSources() {
        val gradle = GradleClasspath.read(demo)

        assertThat(gradle.classpath.map { it.fileName.toString() })
            .anyMatch { it.startsWith("update-loop-jvm") }
            .anyMatch { it.startsWith("kotlin-stdlib-") }
        assertThat(gradle.sourceRoots.map { it.toFile().canonicalFile })
            .contains(File(demo, "src/main/kotlin").canonicalFile)
            .describedAs("the demo compiles @Node/@Diagram from source")
            .contains(File(GuessGameHeadlessTest.repoRoot, "annotations/src/main/kotlin").canonicalFile)
    }

    @Test
    fun opensTheDemoProjectFromGradleAlone() {
        StandaloneProject.openGradle(demo).use { project ->
            val guessGame = project.definitions().single { it.definition.name == "GuessGame" }
            assertThat(guessGame.definition.body).isEqualTo(GuessGameHeadlessTest.GUESS_GAME_BODY)
            project.files.forEach { assertThat(project.compilerErrors(it)).describedAs(it.name).isEmpty() }
        }
    }

    @Test
    fun parsesTheInitScriptOutput() {
        val parsed = GradleClasspath.parse(
            listOf("JVM_TARGET 21", "CP /libs/a.jar", "CP /libs/a.jar", "SRC /src/main/kotlin", "noise"),
        )
        assertThat(parsed.jvmTarget).isEqualTo("21")
        assertThat(parsed.classpath.map(Any::toString)).containsExactly("/libs/a.jar")
        assertThat(parsed.sourceRoots.map(Any::toString)).containsExactly("/src/main/kotlin")
    }
}
