package com.genovich.visualide.actions

import com.genovich.visualide.analysis.Call
import com.genovich.visualide.analysis.Expr
import com.genovich.visualide.analysis.QualifiedCall

/**
 * Recognizes `com.genovich.components.Show(flow)` — the assembly-plane expression
 * ([ActionDefinition.generateAssembly]) that marks a port as a T-function (design.md §1.6, §5.1).
 * `Show` is currently the *only* recognized T-function binding (`docs/example-rung3.md` records
 * "customizable T-function recognition" and "multiple T-functions per project" as open hypotheses
 * still to validate, not yet supported) — the sole implementation of [ActionDefinition.PortDefault].
 *
 * Not an [ActionLayout.ExpressionParser]: `Show` binds a *dependency-plane* default-parameter
 * value, not a function-body node, so it has no place in [ActionLayout.parse]'s dispatcher.
 * [ActionDefinition.parseAssembly] (design.md §2.8's dependency-plane round-trip) calls [parse]
 * for each assembly parameter with a default expression, to tell a `Show`-defaulted T-function
 * port apart from a required one.
 */
object Show : ActionDefinition.PortDefault {
    const val SHOW_FQN = "com.genovich.components.Show"

    /** On success, the single `flow` argument expression. */
    fun parse(expression: Expr): Result<Expr> = runCatching {
        checkNotNull(expression as? QualifiedCall) { "not a qualified call expression" }
            .let { checkNotNull(it.selector as? Call) { "selector should be a call expression" } }
            // The real library's `Show` is a data class, so this is a constructor call: match on the
            // resolved callee (the class FQN), not the JVM-side resolved name.
            .also { check(it.signature?.fqName == SHOW_FQN) { "callee should be $SHOW_FQN" } }
            .arguments
            .also { check(it.size == 1) { "Show should have exactly one argument" } }
            .single()
    }.recoverCatching {
        throw Exception("failed to parse a Show(...) expression", it)
    }
}
