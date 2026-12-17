package com.genovich.visualide.actions

import com.genovich.visualide.analysis.Call
import com.genovich.visualide.analysis.Expr
import com.genovich.visualide.analysis.nestedPortCalls

data class Action(
    val name: String = "New Action",
) : ActionLayout {

    override fun iterator(): Iterator<ActionLayout> = iterator {
        yield(this@Action)
    }

    override fun generate(input: String): String = "`$name`($input)"

    override fun inferOwnType(
        input: String,
        fresh: () -> String,
        ports: MutableMap<String, Pair<String, String>>,
        scope: MutableMap<String, String>,
        observe: ActionLayout.TypeObserver,
    ): String = ports.getOrPut(name) { input to fresh() }.second

    companion object : ActionLayout.ExpressionParser<Action> {
        override fun parse(expression: Expr): Result<Action> = runCatching {
            checkNotNull(expression as? Call) { "is not a call expression" }
                .also { check(it.methodName == "invoke") { "should have `invoke` method" } }
                .also { call ->
                    call.arguments.flatMap { it.nestedPortCalls }.firstOrNull()?.let { nested ->
                        error("its argument calls the port `${nested.receiver?.sourceText}`: the model would drop that call. Make it a step of its own (`val stepN = ${nested.sourceText}`) and pass its result")
                    }
                }
                .let { checkNotNull(it.receiver) { "`invoke` expression should have a receiver" } }
                .let { checkNotNull(it.resolvedName) { "failed to resolve named element" } }
                .let { Action(it) }
        }.recoverCatching {
            throw Exception("failed to parse an ${Action::class.qualifiedName}", it)
        }
    }
}