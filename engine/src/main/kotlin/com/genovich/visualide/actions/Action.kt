package com.genovich.visualide.actions

import com.genovich.visualide.analysis.Call
import com.genovich.visualide.analysis.Expr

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
         * node then the port: a [Passing]. `port()`, a port declared `suspend () -> Out`, takes
         * `Unit`. A port has one input, so several arguments are an error: the model has no place
         * for the others and would drop them.
         */
        override fun parse(expression: Expr): Result<ActionLayout> = runCatching {
            val call = checkNotNull(expression as? Call) { "is not a call expression" }
            check(call.methodName == "invoke") { "should have `invoke` method" }
            val receiver = checkNotNull(call.receiver) { "`invoke` expression should have a receiver" }
            val action = Action(checkNotNull(receiver.resolvedName) { "failed to resolve named element" })
            check(call.arguments.size <= 1) {
                "`${action.name}` is called with ${call.arguments.size} inputs, a port takes one: the model would drop the others. Give it one input class"
            }
            val argument = call.arguments.singleOrNull()
                ?: return@runCatching Passing.then(Literal(Literal.UNIT), action)
            Passing.argumentStep(argument)?.let { Passing.then(it, action) } ?: action
        }.recoverCatching {
            throw Exception("failed to parse an ${Action::class.qualifiedName}", it)
        }
    }
}
