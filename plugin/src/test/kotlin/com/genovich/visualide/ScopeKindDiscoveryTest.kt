package com.genovich.visualide

import com.genovich.visualide.actions.NodePalette
import com.genovich.visualide.actions.ScopeKind
import com.genovich.visualide.analysis.KotlinAnalysis
import com.intellij.openapi.application.smartReadAction
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat

/**
 * The pluggable palette's first proof (plan, "Now" step 3): the plugin hardcodes no control-flow
 * library function, yet discovers `whileActive` purely from the signature in the real
 * `com.genovich.components:while-active-jvm:0.2.0` jar attached to the project.
 */
class ScopeKindDiscoveryTest : BasePlatformTestCase() {

    override fun getProjectDescriptor(): LightProjectDescriptor = ComponentsProjectDescriptor

    fun testDiscoversWhileActiveFromTheRealLibrary() {
        val palette = runBlocking {
            smartReadAction(project) {
                NodePalette.of(
                    KotlinAnalysis.discoverTopLevelFunctions(project, GlobalSearchScope.allScope(project))
                )
            }
        }

        assertThat(palette.scopeKinds).contains(WHILE_ACTIVE)
        assertThat(palette.scopeKinds.map { it.fqName })
            .describedAs("Kotlin's own stdlib (run, repeat, …) is language-construct territory")
            .noneMatch { it.startsWith("kotlin.") }
        assertThat(palette.scopeKinds.map { it.fqName })
            .describedAs("`internal` library functions aren't callable, so they aren't nodes")
            .doesNotContain("kotlinx.coroutines.internal.loop")
    }

    fun testUserSourceFunctionsOfTheSameShapeAreNodesToo() {
        // A project's own inline helper is just as much a node as a library's.
        myFixture.addFileToProject(
            "my/flow/Retry.kt",
            """
            package my.flow

            inline fun <T> retrying(block: () -> T): T = block()
            inline fun notAScope(times: Int, block: () -> Unit) = repeat(times) { block() }
            internal inline fun <T> hidden(block: () -> T): T = block()
            """.trimIndent(),
        )

        val kinds = runBlocking {
            smartReadAction(project) {
                NodePalette.of(
                    KotlinAnalysis.discoverTopLevelFunctions(project, GlobalSearchScope.allScope(project))
                ).scopeKinds
            }
        }

        assertThat(kinds).contains(ScopeKind("my.flow.retrying", ScopeKind.Returns.BlockResult))
        assertThat(kinds.map { it.fqName }).doesNotContain("my.flow.notAScope", "my.flow.hidden")
    }
}
