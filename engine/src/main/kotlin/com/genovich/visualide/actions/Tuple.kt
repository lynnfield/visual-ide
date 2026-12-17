package com.genovich.visualide.actions

import com.genovich.visualide.analysis.Call
import com.genovich.visualide.analysis.Expr
import com.genovich.visualide.analysis.QualifiedCall
import com.genovich.visualide.types.TYPE_NOTHING

/**
 * Tuple (design.md §2.5): `first to second` — a product of two values, both computed from the
 * *same* incoming value (a fan-out, not a chain — matches [ScopeCall]
 * already passing its own `input` down into a nested slot unchanged).
 *
 * **Canonical form uses `.to(...)` dot-call syntax, not the infix `a to b` operator form.** The
 * engine's IR (`analysis.Expr`) only recognizes named dot-calls/qualified-calls
 * ([QualifiedCall]/[Call]) reliably (design.md D12); infix-operator UAST recognition is a
 * separate, more involved shape (`UBinaryExpression`) not covered by this rung's IR and is
 * deferred. `a.to(b)` is 100% semantically equivalent Kotlin — `to` is simply an infix-declared
 * extension function, callable either way.
 */
data class Tuple(
    val first: ActionLayout? = null,
    val second: ActionLayout? = null,
) : ActionLayout {

    override fun iterator(): Iterator<ActionLayout> = iterator {
        yield(this@Tuple)
        first?.also { yieldAll(it) }
        second?.also { yieldAll(it) }
    }

    override fun generate(input: String): String =
        "${first?.generate(input) ?: TodoStub.generate()}.to(${second?.generate(input) ?: TodoStub.generate()})"

    override fun inferOwnType(
        input: String,
        fresh: () -> String,
        ports: MutableMap<String, Pair<String, String>>,
        scope: MutableMap<String, String>,
        observe: ActionLayout.TypeObserver,
    ): String {
        val firstType = first?.inferType(input, fresh, ports, scope, observe) ?: TYPE_NOTHING
        val secondType = second?.inferType(input, fresh, ports, scope, observe) ?: TYPE_NOTHING
        return "kotlin.Pair<$firstType, $secondType>"
    }

    companion object : ActionLayout.ExpressionParser<Tuple> {
        const val TO_FQN = "kotlin.to"

        override fun parse(expression: Expr): Result<Tuple> = runCatching {
            checkNotNull(expression as? QualifiedCall) { "not a qualified call expression" }
                .also { check(it.resolvedQualifiedName == TO_FQN) { "name should be $TO_FQN" } }
                .let { qualifiedCall ->
                    val secondArgument = checkNotNull(qualifiedCall.selector as? Call) { "selector should be a call expression" }
                        .arguments
                        .also { check(it.size == 1) { "`to` should have exactly one argument" } }
                        .single()
                    Tuple(
                        first = checkNotNull(ActionLayout.parse(qualifiedCall.receiver).getOrThrow()) { "failed to convert the first element to an ActionLayout" },
                        second = checkNotNull(ActionLayout.parse(secondArgument).getOrThrow()) { "failed to convert the second element to an ActionLayout" },
                    )
                }
        }.recoverCatching {
            throw Exception("failed to parse ${Tuple::class.qualifiedName}", it)
        }
    }
}
