package com.genovich.visualide.actions

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.genovich.visualide.analysis.Call
import com.genovich.visualide.analysis.Expr
import com.genovich.visualide.analysis.FunctionSignature
import com.genovich.visualide.analysis.QualifiedCall
import com.genovich.visualide.analysis.SealedCase
import com.genovich.visualide.analysis.TypeShape
import com.genovich.visualide.ui.LocalNodePalette
import com.genovich.visualide.ui.TextBlock

/**
 * design.md §2.5's **Construct** value-plumbing node, single-argument form: wraps the incoming
 * value in a class, `com.example.Wrapper(input)`. A Kotlin language construct (a constructor
 * call), so the node itself is built in; *which* classes it builds comes from signatures.
 *
 * Its first use is ending a [StateLoop] step: `OneOf.First(state)` loops again, `OneOf.Second(x)`
 * exits — the diagram labels those by role (↺ again / exit) when the palette knows the loop.
 */
data class Construct(val kind: ConstructKind) : ActionLayout {

    override fun iterator(): Iterator<ActionLayout> = iterator { yield(this@Construct) }

    @Composable
    override fun Render(onRemove: () -> Unit, modifier: Modifier) {
        val palette = LocalNodePalette.current
        val label = palette.loopKinds.firstNotNullOfOrNull { loop ->
            when (kind) {
                loop.again -> "↺ ${loop.label}: again"
                loop.exit -> "⏏ ${loop.label}: exit"
                else -> null
            }
        } ?: kind.label
        TextBlock(text = label, onRemove = onRemove, modifier = modifier)
    }

    override fun generate(input: String): String = "${kind.fqName}($input)"

    /**
     * Also records the wrapped type under [scopeKeyOf] (first occurrence wins, like port types),
     * which is how an enclosing [StateLoop] learns its result type from its exit case.
     */
    override fun inferType(
        input: String,
        fresh: () -> String,
        ports: MutableMap<String, Pair<String, String>>,
        scope: MutableMap<String, String>,
    ): String {
        scope.getOrPut(scopeKeyOf(kind)) { input }
        return if (kind.isGeneric) "${kind.fqName}<$input>" else kind.fqName
    }

    companion object : ActionLayout.ExpressionParser<Construct> {
        /** Not a valid identifier, so it can never collide with a [Ref] name in the same scope. */
        fun scopeKeyOf(kind: ConstructKind): String = "construct:${kind.fqName}"

        override fun parse(expression: Expr): Result<Construct> = runCatching {
            // Generated fully qualified (design.md D6): `pkg.Outer.Case(x)` is a qualified call
            // whose selector is the constructor call itself.
            val call = checkNotNull(
                (expression as? QualifiedCall)?.selector as? Call ?: expression as? Call
            ) { "not a call expression" }
            val signature = checkNotNull(call.signature) { "callee did not resolve" }
            check(signature.isConstructor) { "${signature.fqName} is not a constructor" }
            check(call.arguments.size == 1) { "Construct takes exactly one argument" }
            Construct(checkNotNull(ConstructKind.of(signature)) { "unsupported constructor shape" })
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
        /** From a resolved constructor call. */
        fun of(signature: FunctionSignature): ConstructKind? {
            if (!signature.isConstructor) return null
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
