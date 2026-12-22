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
    fun runsTheProjectsGradleOnTheJdkTheUserChose() {
        fun gradleEnvironment(engine: Map<String, String>) =
            (engine.toMutableMap()).also { GradleClasspath.projectJavaHome(engine, it) }

        assertThat(gradleEnvironment(mapOf("JAVA_HOME" to "/jdk21", "VISUAL_IDE_PROJECT_JAVA_HOME" to "/jdk17")))
            .describedAs("the launcher swapped JAVA_HOME for the engine: the project gets its own back")
            .isEqualTo(mapOf("JAVA_HOME" to "/jdk17"))
        assertThat(gradleEnvironment(mapOf("JAVA_HOME" to "/jdk21", "VISUAL_IDE_PROJECT_JAVA_HOME" to "")))
            .describedAs("JAVA_HOME was unset before the launcher set it")
            .isEmpty()
        assertThat(gradleEnvironment(mapOf("JAVA_HOME" to "/jdk21")))
            .describedAs("the launcher left JAVA_HOME alone")
            .isEqualTo(mapOf("JAVA_HOME" to "/jdk21"))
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

    @Test
    fun everyLineSurvivesTheCache() {
        val gradle = GradleClasspath.parse(
            listOf("CP /a.jar", "SRC /jvmMain", "COMMON /commonMain", "JVM_TARGET 21", "SKIP :ui", "INCLUDED /components", "TESTS /jvmTest"),
        )
        assertThat(gradle.testRoots.map(Any::toString)).containsExactly("/jvmTest")
        assertThat(gradle.sourceRoots.map(Any::toString)).containsExactly("/jvmMain", "/commonMain")
        assertThat(gradle.commonSourceRoots.map(Any::toString)).containsExactly("/commonMain")
        assertThat(gradle.skippedModules).containsExactly(":ui")
        assertThat(gradle.includedBuilds.map(Any::toString)).containsExactly("/components")
        assertThat(GradleClasspath.parse(gradle.format())).isEqualTo(gradle)
    }
}
