package com.genovich.visualide.actions

import com.genovich.visualide.analysis.Expr
import com.genovich.visualide.analysis.QualifiedCall
import com.genovich.visualide.analysis.Reference

/**
 * design.md §2.5's **Project** value-plumbing node: reads one property of the value flowing in,
 * `input.property` — e.g. `loaded.first` to take the value out of a `OneOf.First` case.
 *
 * `name.property` reads the value flowing in (a name is not a step, as for a port call's argument);
 * `f(x).property` is `f` then the projection (a [Passing]). Generated, it is a step of its own:
 * `val step2 = step1.first`.
 */
data class Project(val property: String) : ActionLayout {

    override fun iterator(): Iterator<ActionLayout> = iterator { yield(this@Project) }

    override fun generate(input: String): String = "$input.$property"

    /** The engine has no member types, so a projection's type is a fresh type variable. */
    override fun inferOwnType(
        input: String,
        fresh: () -> String,
        ports: MutableMap<String, Pair<String, String>>,
        scope: MutableMap<String, String>,
        observe: ActionLayout.TypeObserver,
    ): String = fresh()

    companion object : ActionLayout.ExpressionParser<ActionLayout> {
        override fun parse(expression: Expr): Result<ActionLayout> = runCatching {
            val qualified = checkNotNull(expression as? QualifiedCall) { "not a qualified expression" }
            val property = checkNotNull(qualified.selector as? Reference) { "not a property read" }
            val name = checkNotNull(property.resolvedName) { "the property didn't resolve" }
            // `kotlin.Unit`, `pkg.Object`: a fully qualified name, not a read off a value.
            check(qualified.resolvedQualifiedName != qualified.sourceText) { "a qualified name, not a property read" }
            val receiver = checkNotNull(ActionLayout.parse(qualified.receiver).getOrThrow()) { "the receiver didn't parse" }
            // A name is the value flowing in, as for a port call's argument; anything else runs first.
            if (receiver is Ref) Project(name) else Passing.then(receiver, Project(name))
        }.recoverCatching {
            throw Exception("failed to parse ${Project::class.qualifiedName}", it)
        }
    }
}
