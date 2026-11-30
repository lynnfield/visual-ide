package com.genovich.visualide

import com.genovich.visualide.actions.Action
import com.genovich.visualide.actions.ActionDefinition
import com.genovich.visualide.actions.Passing
import com.genovich.visualide.actions.ScopeCall
import com.genovich.visualide.actions.Show
import com.genovich.visualide.toolWindow.DefinitionWriter
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtFile
import kotlin.uuid.ExperimentalUuidApi

/**
 * Plan step "Fix Save": generated files land next to the file the definition came from, in its
 * package (not a hardcoded `src/main/kotlin/com/example`), replacing the class in place without
 * touching the rest of that file, and the output is reformatted.
 */
@OptIn(ExperimentalUuidApi::class)
class DefinitionWriterTest : BasePlatformTestCase() {

    override fun getTestDataPath(): String = "src/test/testData"

    override fun getProjectDescriptor(): LightProjectDescriptor = ComponentsProjectDescriptor

    private fun guessLoop() = ActionDefinition(
        name = "GuessLoop",
        body = ScopeCall(WHILE_ACTIVE, Passing(listOf(Action("readGuess"), Action("checkGuess")))),
    )

    fun testReplacesTheClassInPlaceAndWritesSiblingsInTheSamePackage() {
        myFixture.copyFileToProject("specimen/Components.kt", "com/genovich/components/Components.kt")
        val origin = myFixture.addFileToProject(
            "my/game/Game.kt",
            """
            package my.game

            class GuessLoop

            fun keepMe() = 42
            """.trimIndent(),
        ) as KtFile

        val definition = guessLoop().apply { portDefaults.value = mapOf("readGuess" to Show) }
        val written = WriteCommandAction.writeCommandAction(project).compute<KtFile, Throwable> {
            DefinitionWriter(project).write(definition, origin) as KtFile
        }

        assertThat(written).describedAs("the class is replaced inside its own file").isSameAs(origin)
        assertThat(origin.packageFqName.asString()).isEqualTo("my.game")
        assertThat(origin.declarations.mapNotNull { it.name })
            .describedAs("other declarations in the file survive")
            .containsExactly("GuessLoop", "keepMe")
        assertThat((origin.declarations.first() as KtClass).getSuperTypeListEntries())
            .describedAs("the placeholder class was replaced by the generated one")
            .isNotEmpty()

        val directory = origin.containingDirectory!!
        listOf("GuessLoopAssembly.kt", "GuessLoopUiStateFlow.kt").forEach { name ->
            val sibling = directory.findFile(name) as? KtFile
            assertThat(sibling).describedAs("$name is written next to Game.kt").isNotNull()
            assertThat(sibling!!.packageFqName.asString()).describedAs("$name's package").isEqualTo("my.game")
        }
        assertThat(myFixture.tempDirFixture.getFile("src/main/kotlin")).describedAs("no hardcoded source root").isNull()
    }

    fun testCreatesANewFileNextToTheOriginWhenTheClassIsNew() {
        myFixture.copyFileToProject("specimen/Components.kt", "com/genovich/components/Components.kt")
        val origin = myFixture.addFileToProject("my/game/Other.kt", "package my.game\n\nfun other() = 1\n") as KtFile

        val written = WriteCommandAction.writeCommandAction(project).compute<KtFile, Throwable> {
            DefinitionWriter(project).write(guessLoop(), origin) as KtFile
        }

        assertThat(written.name).isEqualTo("GuessLoop.kt")
        assertThat(written.containingDirectory).isEqualTo(origin.containingDirectory)
        assertThat(written.packageFqName.asString()).isEqualTo("my.game")
        assertThat(origin.text).describedAs("the origin file is untouched").isEqualTo("package my.game\n\nfun other() = 1\n")
        assertThat(written.text)
            .describedAs("output is reformatted: no blank-line soup, ends with the class")
            .startsWith("package my.game\n\n")
            .doesNotContain("\n\n\n")
    }
}
