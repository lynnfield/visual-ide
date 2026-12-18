package com.genovich.visualide

import com.genovich.visualide.actions.Action
import com.genovich.visualide.actions.ActionLayout
import com.genovich.visualide.actions.flowing
import com.genovich.visualide.actions.Passing
import com.genovich.visualide.actions.ScopeCall
import com.genovich.visualide.analysis.Call
import com.genovich.visualide.analysis.Expr
import com.genovich.visualide.analysis.ExprStmt
import com.genovich.visualide.analysis.Lambda
import com.genovich.visualide.analysis.QualifiedCall
import com.genovich.visualide.analysis.Reference
import com.genovich.visualide.analysis.ValStmt
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The parser dispatcher on hand-built IR, with no host at all: what the headless engine runs.
 */
class ActionLayoutParseTest {

    private fun port(name: String, argument: String) = Call(
        sourceText = "`$name`($argument)",
        resolvedName = "invoke",
        resolvedQualifiedName = "com.genovich.components.Action.invoke",
        methodName = "invoke",
        receiver = Reference(name, name, null),
        arguments = listOf(Reference(argument, argument, null)),
    )

    /** `run { val step1 = <inner>; step1 }`, as both adapters report it. */
    private fun run(inner: Expr) = Call(
        sourceText = "run { … }",
        resolvedName = "run",
        resolvedQualifiedName = "kotlin.run",
        methodName = "run",
        receiver = null,
        arguments = listOf(
            Lambda(
                sourceText = "{ … }",
                statements = listOf(
                    ValStmt("val step1 = …", "step1", inner),
                    ExprStmt("step1", Reference("step1", "step1", null)),
                ),
            )
        ),
    )

    private fun whileActive(body: Expr) = Call(
        sourceText = "whileActive { … }",
        resolvedName = "whileActive",
        resolvedQualifiedName = WHILE_ACTIVE.fqName,
        methodName = "whileActive",
        receiver = null,
        arguments = listOf(Lambda("{ … }", listOf(ExprStmt(body.sourceText, body)))),
        signature = signature(fqName = WHILE_ACTIVE.fqName),
    )

    @Test
    fun deepNestingParsesOnOneThread() {
        // The old parallel race parked a pool worker per nesting level and deadlocked once a tree
        // nested deeper than the pool had workers. 64 levels on a single-thread executor.
        var expr: Expr = port("leaf", "input")
        var expected: ActionLayout = Action("leaf")
        repeat(64) {
            expr = run(expr)
            expected = Passing(listOf(expected))
        }
        val executor = Executors.newSingleThreadExecutor()
        try {
            val parsed = executor.submit<ActionLayout?> { ActionLayout.parse(expr).getOrThrow()?.flowing("input") }
                .get(30, TimeUnit.SECONDS)
            assertThat(parsed).isEqualTo(expected)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun passingMatchesTheKotlinFqNameNotTheJvmFacade() {
        assertThat(ActionLayout.parse(run(port("a", "input"))).getOrThrow()?.flowing("input"))
            .isEqualTo(Passing(listOf(Action("a"))))

        val facadeNamed = run(port("a", "input")).copy(resolvedQualifiedName = "kotlin.StandardKt.run")
        assertThat(ActionLayout.parse(facadeNamed).isFailure).isTrue()
    }

    @Test
    fun importedAndFullyQualifiedCallsParseTheSame() {
        val imported = whileActive(port("a", "input"))
        val qualified = QualifiedCall(
            sourceText = "com.genovich.components.whileActive { … }",
            resolvedName = "whileActive",
            resolvedQualifiedName = WHILE_ACTIVE.fqName,
            receiver = Reference("com.genovich.components", "components", "com.genovich.components"),
            selector = imported,
        )
        val expected = ScopeCall(WHILE_ACTIVE, Action("a"))

        assertThat(ActionLayout.parse(qualified).getOrThrow()?.flowing("input")).isEqualTo(expected)
        assertThat(ActionLayout.parse(imported).getOrThrow()?.flowing("input")).isEqualTo(expected)
    }
}
