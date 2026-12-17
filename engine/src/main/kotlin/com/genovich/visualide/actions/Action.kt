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

    companion object : ActionLayout.ExpressionParser<ActionLayout> {
        /**
         * `port(x)`. When `x` is itself a node (`f(g(y))`, `show(loaded.first)`), the call is that
         * node then the port: a [Passing]. Several arguments are read as plain values, and none of
         * them may call a port.
         */
        override fun parse(expression: Expr): Result<ActionLayout> = runCatching {
            val call = checkNotNull(expression as? Call) { "is not a call expression" }
            check(call.methodName == "invoke") { "should have `invoke` method" }
            val receiver = checkNotNull(call.receiver) { "`invoke` expression should have a receiver" }
            val action = Action(checkNotNull(receiver.resolvedName) { "failed to resolve named element" })
            val argument = call.arguments.singleOrNull()
            if (argument == null) {
                call.arguments.flatMap { it.nestedPortCalls }.firstOrNull()?.let { nested ->
                    error("an argument calls the port `${nested.receiver?.sourceText}`: the model would drop that call. Make it a step of its own and pass its result")
                }
                return@runCatching action
            }
            Passing.argumentStep(argument)?.let { Passing.then(it, action) } ?: action
        }.recoverCatching {
            throw Exception("failed to parse an ${Action::class.qualifiedName}", it)
        }
    }
}
