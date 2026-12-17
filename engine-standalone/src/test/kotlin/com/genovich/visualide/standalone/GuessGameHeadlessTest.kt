package com.genovich.visualide.standalone

import com.genovich.visualide.actions.Action
import com.genovich.visualide.actions.ActionDefinition
import com.genovich.visualide.actions.Branch
import com.genovich.visualide.actions.Construct
import com.genovich.visualide.actions.ConstructKind
import com.genovich.visualide.actions.LoopKind
import com.genovich.visualide.actions.Passing
import com.genovich.visualide.actions.Ref
import com.genovich.visualide.actions.ScopeKind
import com.genovich.visualide.actions.EndlessLoopKind
import com.genovich.visualide.actions.RaceKind
import com.genovich.visualide.actions.Show
import com.genovich.visualide.actions.StateLoop
import com.genovich.visualide.actions.Tuple
import com.genovich.visualide.analysis.DeclaredTypes
import com.genovich.visualide.graph.FlowGraph
import org.assertj.core.api.Assertions.assertThat
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.nio.file.Path
import kotlin.uuid.ExperimentalUuidApi

/**
 * The plugin's GuessGame round-trip checks, run headless: the demo project's generated GuessGame
 * through the standalone Analysis API adapter, with no IDE. Parses into the same tree the plugin
 * tests expect (`StateLoopTest`), regenerates the file byte for byte, recovers both T-function
 * ports from `GuessGameAssembly.kt`, and infers the palette from the real 0.2.0 jars.
 */
@OptIn(ExperimentalUuidApi::class)
class GuessGameHeadlessTest {

    companion object {
        private lateinit var project: StandaloneProject

        val repoRoot = File(checkNotNull(System.getProperty("visualide.repoRoot")) { "run through Gradle" })
        private val demoSources = File(repoRoot, "demo/GuessGameDemo/src/main/kotlin")

        @BeforeClass
        @JvmStatic
        fun open() {
            project = StandaloneProject.open(
                sourceRoots = listOf(
                    demoSources,
                    File(repoRoot, "annotations/src/main/kotlin"),
                    // GuessGame as people and agents write it: imports, no backticks, no annotations.
                    File(repoRoot, "plugin/src/test/testData/specimen/GuessGameWithImports.kt"),
                ).map(File::toPath),
                classpath = componentsLibrary(),
                jvmTarget = "21",
            )
        }

        @AfterClass
        @JvmStatic
        fun close() = project.close()

        /** The real published jars, from the build's `componentsLibrary` configuration. */
        fun componentsLibrary(): List<Path> =
            checkNotNull(System.getProperty("visualide.componentsLibrary")) { "run through Gradle" }
                .split(File.pathSeparatorChar)
                .filter { it.isNotBlank() }
                .map { File(it).toPath() }

        val UPDATE_LOOP_UNTIL = LoopKind(
            fqName = "com.genovich.components.updateLoopUntil",
            again = ConstructKind("com.genovich.components.OneOf.First", isGeneric = true),
            exit = ConstructKind("com.genovich.components.OneOf.Second", isGeneric = true),
        )

        private fun again() = Passing(listOf(Action("showResult"), Ref(StateLoop.STATE_NAME), Construct(UPDATE_LOOP_UNTIL.again)))

        /** The same tree as the plugin's `StateLoopTest.guessGame()`. */
        val GUESS_GAME_BODY = StateLoop(
            UPDATE_LOOP_UNTIL,
            Passing(
                listOf(
                    Action("askGuess"),
                    Tuple(Ref(StateLoop.STATE_NAME), Ref("step1")),
                    Action("compare"),
                    Branch(
                        listOf(
                            Branch.Case("specimen.TooLow", again()),
                            Branch.Case("specimen.TooHigh", again()),
                            Branch.Case(
                                "specimen.Correct",
                                Passing(listOf(Action("showResult"), Construct(UPDATE_LOOP_UNTIL.exit))),
                            ),
                        ),
                    ),
                ),
            ),
        )
    }

    private fun definition(name: String) = project.definitions().single { it.definition.name == name }

    @Test
    fun everyFileTypeChecks() {
        project.files.forEach { file ->
            assertThat(project.compilerErrors(file)).describedAs(file.name).isEmpty()
        }
    }

    @Test
    fun guessGameParsesIntoTheExpectedTree() {
        val (_, guessGame, bodyError) = definition("GuessGame")
        assertThat(bodyError).isNull()
        assertThat(guessGame.body).isEqualTo(GUESS_GAME_BODY)
        assertThat(guessGame.isDrifted).isFalse()
    }

    @Test
    fun guessGameRegeneratesByteForByte() {
        val (file, guessGame) = definition("GuessGame")
        val onDisk = File(demoSources, "specimen/GuessGame.kt").readText()
        assertThat(file.text).isEqualTo(onDisk)
        assertThat("package specimen\n\n${guessGame.generate()}\n").isEqualTo(onDisk)
    }

    @Test
    fun companionFilesRegenerateByteForByte() {
        // What the MCP server's `generate` writes: formatted, since nothing reformats it afterwards.
        val guessGame = definition("GuessGame").definition
        assertThat("package specimen\n\n${guessGame.generateAssembly()}\n")
            .isEqualTo(File(demoSources, "specimen/GuessGameAssembly.kt").readText())
        assertThat("package specimen\n\n${guessGame.generateUiStateFlow()}\n")
            .isEqualTo(File(demoSources, "specimen/GuessGameUiStateFlow.kt").readText())
    }

    @Test
    fun tFunctionPortsComeBackFromTheAssembly() {
        assertThat(definition("GuessGame").definition.portDefaults)
            .isEqualTo(mapOf("askGuess" to Show, "showResult" to Show))
    }

    @Test
    fun realPortTypesComeFromTheClass() {
        val guessGame = definition("GuessGame").definition
        assertThat(guessGame.declaredTypes).isEqualTo(
            DeclaredTypes(
                typeParameters = emptyList(),
                inputType = "kotlin.Int",
                outputType = "kotlin.Unit",
                ports = mapOf(
                    "askGuess" to ("kotlin.Int" to "kotlin.Int"),
                    "compare" to ("kotlin.Pair<kotlin.Int, kotlin.Int>" to "specimen.Comparison"),
                    "showResult" to ("specimen.Comparison" to "kotlin.Unit"),
                ),
            ),
        )
        val graph = FlowGraph.definitionOf(guessGame)
        val compare = graph.nodes.single { it.attrs["port"] == "compare" }
        assertThat(compare.attrs["inputType"]).isEqualTo("kotlin.Pair<kotlin.Int, kotlin.Int>")
        assertThat(compare.attrs["outputType"]).isEqualTo("specimen.Comparison")
    }

    @Test
    fun typesWrittenWithImportsReadFullyQualified() {
        // Generic, imported `Pair`: type parameters stay bare, classes come back qualified.
        assertThat(definition("GuessGameWithImports").definition.declaredTypes).isEqualTo(
            DeclaredTypes(
                typeParameters = listOf("Input", "T1", "T2", "T3"),
                inputType = "Input",
                outputType = "T3",
                ports = mapOf(
                    "askGuess" to ("Input" to "T1"),
                    "compare" to ("kotlin.Pair<Input, T1>" to "T2"),
                    "showResult" to ("T2" to "T3"),
                ),
            ),
        )
    }

    @Test
    fun importsParseToTheSameTree() {
        val (_, written, bodyError) = definition("GuessGameWithImports")
        assertThat(bodyError).isNull()
        assertThat(written.body).isEqualTo(GUESS_GAME_BODY)
        assertThat(written.isDrifted).describedAs("no @Diagram, nothing to drift from").isFalse()
    }

    @Test
    fun paletteComesFromTheJarsWithoutInternals() {
        val palette = project.palette()
        assertThat(palette.scopeKinds)
            .describedAs("whileActive only: kotlinx.coroutines.internal.loop is internal")
            .containsExactly(ScopeKind("com.genovich.components.whileActive", ScopeKind.Returns.Nothing))
        assertThat(palette.loopKinds).containsExactly(UPDATE_LOOP_UNTIL)
        assertThat(palette.endlessLoopKinds).containsExactly(EndlessLoopKind("com.genovich.components.updateLoop"))
        // Not inline, and its last branch a vararg: the real overloads all classify as one race.
        assertThat(palette.raceKinds).containsExactly(RaceKind("com.genovich.components.parallel"))
    }
}
