package com.genovich.visualide

import com.genovich.visualide.actions.Action
import com.genovich.visualide.actions.ActionDefinition
import com.genovich.visualide.actions.Branch
import com.genovich.visualide.actions.Construct
import com.genovich.visualide.actions.NodePalette
import com.genovich.visualide.actions.Passing
import com.genovich.visualide.actions.Ref
import com.genovich.visualide.actions.Show
import com.genovich.visualide.actions.StateLoop
import com.genovich.visualide.actions.Tuple
import com.genovich.visualide.analysis.KotlinAnalysis
import com.intellij.openapi.application.smartReadAction
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.uast.UFile
import org.jetbrains.uast.toUElementOfType
import kotlin.uuid.ExperimentalUuidApi

/**
 * The exitable loop (plan, first milestone): GuessGame on the real `updateLoopUntil` + `OneOf`, so
 * the game ends on `Correct` instead of looping forever.
 *
 *     updateLoopUntil(secret) { state ->
 *         guess   = askGuess(state)                       // T-function
 *         result  = compare(state to guess)
 *         when (result) {
 *             TooLow, TooHigh -> showResult(result); OneOf.First(state)     // ↺ ask again
 *             Correct         -> OneOf.Second(showResult(result))            // exit with the answer
 *         }
 *     }
 *
 * `updateLoopUntil`, `OneOf.First` and `OneOf.Second` are discovered from the real jars, not named
 * by the plugin.
 */
@OptIn(ExperimentalUuidApi::class)
class StateLoopTest : BasePlatformTestCase() {

    override fun getTestDataPath(): String = "src/test/testData"

    override fun getProjectDescriptor(): LightProjectDescriptor = ComponentsProjectDescriptor

    private fun again() = Passing(listOf(Action("showResult"), Ref(StateLoop.STATE_NAME), Construct(UPDATE_LOOP_UNTIL.again)))

    private fun guessGame() = ActionDefinition(
        name = "GuessGame",
        body = StateLoop(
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
        ),
        portDefaults = mapOf("askGuess" to Show, "showResult" to Show),
    )

    fun testDiscoversUpdateLoopUntilFromTheRealLibrary() {
        val palette = runBlocking {
            smartReadAction(project) {
                NodePalette.of(KotlinAnalysis.discoverTopLevelFunctions(project, GlobalSearchScope.allScope(project)))
            }
        }
        assertThat(palette.loopKinds).containsExactly(UPDATE_LOOP_UNTIL)
        assertThat(palette.scopeKinds.map { it.fqName })
            .describedAs("a two-parameter state loop is not a scope call")
            .doesNotContain(UPDATE_LOOP_UNTIL.fqName)
    }

    fun testGuessGameWithExitRoundTrips() {
        addFixtures()

        val code1 = fileFor(guessGame().generate())
        val reparsed = parseDefinition(code1)
        assertThat(reparsed).describedAs("GuessGame should parse back").isNotNull()
        assertThat(fileFor(reparsed!!.generate()))
            .describedAs("generate ∘ parse ∘ generate must be a fixed point")
            .isEqualTo(code1)

        val loop = reparsed.body as? StateLoop
        assertThat(loop?.kind).describedAs("loop kind is inferred at the call site").isEqualTo(UPDATE_LOOP_UNTIL)
        val branch = (loop!!.body as Passing).body.last() as Branch
        val exit = (branch.cases.last().body as Passing).body.last()
        assertThat(exit).isEqualTo(Construct(UPDATE_LOOP_UNTIL.exit))
    }

    fun testGuessGameWrittenWithImportsParsesToTheSameTree() {
        addFixtures()
        // How people and agents write it: imports, no backticks, no @Node/@Diagram.
        val psiFile = myFixture.copyFileToProject("specimen/GuessGameWithImports.kt", "specimen/GuessGameWithImports.kt")
            .let { psiManager.findFile(it)!! }
        val parsed = runBlocking {
            smartReadAction(project) {
                psiFile.toUElementOfType<UFile>()
                    ?.classes
                    ?.firstOrNull()
                    ?.let { ActionDefinition.parse(KotlinAnalysis.parseClass(it)) }
            }
        }
        assertThat(parsed?.body).isEqualTo(guessGame().body)
        assertThat(parsed?.isDrifted).describedAs("no @Diagram, nothing to drift from").isFalse()
    }

    fun testGuessGameWithExitTypeChecks() {
        addFixtures()

        val definition = guessGame()
        assertThat(definition.generate())
            .describedAs("the game now returns showResult's output instead of Nothing")
            .contains(": com.genovich.components.Action<Input, T3>()")
        myFixture.configureByText("GuessGame.kt", fileFor(definition.generate()))
        myFixture.checkHighlighting(false, false, false)
    }

    private fun addFixtures() {
        myFixture.copyFileToProject("specimen/Comparison.kt", "specimen/Comparison.kt")
    }

    private fun fileFor(generatedClass: String): String = "package specimen\n\n$generatedClass\n"

    private fun parseDefinition(source: String): ActionDefinition? {
        val psiFile = myFixture.addFileToProject("GuessGame1.kt", source)
        return runBlocking {
            smartReadAction(project) {
                psiFile.toUElementOfType<UFile>()
                    ?.classes
                    ?.firstOrNull()
                    ?.let { ActionDefinition.parse(KotlinAnalysis.parseClass(it)) }
            }
        }
    }
}
