package com.genovich.visualide.actions

import com.genovich.visualide.analysis.Expr
import com.genovich.visualide.analysis.FunctionSignature
import com.genovich.visualide.analysis.topLevelCall
import com.genovich.visualide.analysis.SealedCase
import com.genovich.visualide.analysis.TypeShape

/**
 * design.md §2.5's **Construct** value-plumbing node. With no [arguments], the single-argument
 * form: wraps the incoming value in a class, `com.example.Wrapper(input)`. A Kotlin language
 * construct (a constructor call), so the node itself is built in; *which* classes it builds comes
 * from signatures.
 *
 * Its first use is ending a [StateLoop] step: `OneOf.First(state)` loops again, `OneOf.Second(x)`
 * exits — the diagram labels those by role (↺ again / exit) when the palette knows the loop.
 *
 * With [arguments] (M6), a class built from several values, each computed from the same incoming
 * value like a [Tuple]'s two: `ArticleState(post, favorite)`, usually [Ref]s to names in scope.
 */
data class Construct(
    val kind: ConstructKind,
    val arguments: List<ActionLayout?> = emptyList(),
) : ActionLayout {

    override fun iterator(): Iterator<ActionLayout> = iterator {
        yield(this@Construct)
        arguments.forEach { argument -> argument?.also { yieldAll(it) } }
    }

    override fun generate(input: String): String =
        if (arguments.isEmpty()) "${kind.fqName}($input)"
        else "${kind.fqName}(${arguments.joinToString { it?.generate(input) ?: TodoStub.generate() }})"

    /**
     * Also records the wrapped type under [scopeKeyOf] (first occurrence wins, like port types),
     * which is how an enclosing [StateLoop] learns its result type from its exit case.
     */
    override fun inferOwnType(
        input: String,
        fresh: () -> String,
        ports: MutableMap<String, Pair<String, String>>,
        scope: MutableMap<String, String>,
        observe: ActionLayout.TypeObserver,
    ): String {
        if (arguments.isNotEmpty()) {
            arguments.forEach { it?.inferType(input, fresh, ports, scope, observe) }
            return kind.fqName
        }
        scope.getOrPut(scopeKeyOf(kind)) { input }
        return if (kind.isGeneric) "${kind.fqName}<$input>" else kind.fqName
    }

    companion object : ActionLayout.ExpressionParser<ActionLayout> {
        /** Not a valid identifier, so it can never collide with a [Ref] name in the same scope. */
        fun scopeKeyOf(kind: ConstructKind): String = "construct:${kind.fqName}"

        override fun parse(expression: Expr): Result<ActionLayout> = runCatching {
            // Generated fully qualified (design.md D6): `pkg.Outer.Case(x)` is a qualified call
            // whose selector is the constructor call itself; imported, it's `Case(x)` or `Outer.Case(x)`.
            val call = checkNotNull(expression.topLevelCall) { "not a call expression" }
            val signature = checkNotNull(call.signature) { "callee did not resolve" }
            check(signature.isConstructor) { "${signature.fqName} is not a constructor" }
            check(call.arguments.isNotEmpty()) { "Construct takes at least one argument" }
            if (call.arguments.size > 1) {
                val kind = checkNotNull(ConstructKind.of(signature)) { "unsupported constructor shape: ${signature.fqName} is generic" }
                return@runCatching Construct(kind, call.arguments.map { argument ->
                    ActionLayout.parse(argument).getOrElse {
                        throw Exception("its argument `${argument.sourceText}` doesn't fit the shape: bind it as a `val` of its own and pass the name", it)
                    }
                })
            }
            val construct = Construct(checkNotNull(ConstructKind.of(signature)) { "unsupported constructor shape" })
            // `OneOf.First(show(x))`: the argument's node, then the constructor.
            Passing.argumentStep(call.arguments.single())?.let { Passing.then(it, construct) } ?: construct
        }.recoverCatching {
            throw Exception("failed to parse ${Construct::class.qualifiedName}", it)
        }
    }
}

/**
 * A class [Construct] can build from one value: either plain (`Wrapper(x)`) or generic in exactly
 * that value (`Box<T>(value: T)` → `Box<X>`), which is all the engine's type inference can state.
 */
data class ConstructKind(val fqName: String, val isGeneric: Boolean) {
    val label: String get() = fqName.split('.').dropWhile { it.firstOrNull()?.isLowerCase() == true }.joinToString(".")

    companion object {
        /** From a resolved constructor call: one value, or several into a class that isn't generic. */
        fun of(signature: FunctionSignature): ConstructKind? {
            if (!signature.isConstructor) return null
            val result0 = signature.returnType as? TypeShape.Class ?: return null
            if (signature.valueParameters.size > 1) {
                return if (result0.typeArguments.isEmpty()) ConstructKind(signature.fqName, isGeneric = false) else null
            }
            val parameter = signature.valueParameters.singleOrNull()?.type ?: return null
            val result = signature.returnType as? TypeShape.Class ?: return null
            return when {
                result.typeArguments.isEmpty() -> ConstructKind(signature.fqName, isGeneric = false)
                result.typeArguments == listOf(parameter) && parameter is TypeShape.TypeParameter ->
                    ConstructKind(signature.fqName, isGeneric = true)
                else -> null
            }
        }

        /** From a sealed parent's case, as discovered on a loop's step type. */
        fun of(case: SealedCase): ConstructKind? {
            val parameter = case.constructorParameter ?: return null
            return when {
                case.typeParameters.isEmpty() -> ConstructKind(case.fqName, isGeneric = false)
                case.typeParameters.size == 1 && parameter == TypeShape.TypeParameter(case.typeParameters.single()) ->
                    ConstructKind(case.fqName, isGeneric = true)
                else -> null
            }
        }
    }
}
