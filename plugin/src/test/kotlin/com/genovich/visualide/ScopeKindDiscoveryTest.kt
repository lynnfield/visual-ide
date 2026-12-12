package com.genovich.visualide

import com.genovich.visualide.actions.NodePalette
import com.genovich.visualide.actions.ScopeKind
import com.genovich.visualide.analysis.FunctionSignature
import com.genovich.visualide.analysis.KotlinAnalysis
import com.genovich.visualide.analysis.TypeShape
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
    }

    fun testUserSourceFunctionsOfTheSameShapeAreNodesToo() {
        // A project's own inline helper is just as much a node as a library's.
        myFixture.addFileToProject(
            "my/flow/Retry.kt",
            """
            package my.flow

            inline fun <T> retrying(block: () -> T): T = block()
            inline fun notAScope(times: Int, block: () -> Unit) = repeat(times) { block() }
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
        assertThat(kinds.map { it.fqName }).doesNotContain("my.flow.notAScope")
    }

    fun testShapeRulesRejectNonScopeFunctions() {
        fun signature(
            fqName: String = "lib.f",
            isInline: Boolean = true,
            parameters: List<TypeShape> = listOf(TypeShape.Function(0, TypeShape.Other("kotlin.Unit"))),
            returnType: TypeShape = TypeShape.Nothing,
        ) = FunctionSignature(
            fqName = fqName,
            isInline = isInline,
            isTopLevel = true,
            isExtension = false,
            typeParameters = emptyList(),
            valueParameters = parameters.mapIndexed { i, type -> FunctionSignature.Parameter("p$i", type) },
            returnType = returnType,
        )

        assertThat(ScopeKind.of(signature())).isEqualTo(ScopeKind("lib.f", ScopeKind.Returns.Nothing))
        assertThat(ScopeKind.of(signature(isInline = false))).isNull()
        assertThat(ScopeKind.of(signature(fqName = "kotlin.run"))).isNull()
        assertThat(ScopeKind.of(signature(parameters = listOf(TypeShape.Function(1, TypeShape.Nothing))))).isNull()
        assertThat(ScopeKind.of(signature(returnType = TypeShape.Other("kotlin.Int")))).isNull()
    }
}
