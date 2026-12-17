package com.genovich.visualide.actions

import com.genovich.visualide.analysis.Call
import com.genovich.visualide.analysis.Expr
import com.genovich.visualide.analysis.FunctionSignature
import com.genovich.visualide.analysis.Lambda
import com.genovich.visualide.analysis.topLevelCall
import com.genovich.visualide.analysis.TypeShape
import com.genovich.visualide.analysis.singleReturnExpression
import com.genovich.visualide.types.TYPE_NOTHING

/**
 * A library-defined control-flow node: a call to an `inline` top-level function whose only
 * parameter is a no-argument lambda, with that lambda as the node's single slot — e.g. the real
 * `com.genovich.components.whileActive { … }`.
 *
 * Unlike every earlier node, the plugin hardcodes no library name here: [kind] is inferred from
 * the callee's signature ([ScopeKind.of]), either at a parsed call site or by scanning the attached
 * libraries ([NodePalette]). Replaces the hand-written `RepeatWhileActive`/`RetryUntilResult`
 * nodes, whose FQNs had drifted from the published library (plan: "stop hardcoding library
 * names; recognize nodes by signature shape").
 */
data class ScopeCall(
    val kind: ScopeKind,
    val body: ActionLayout? = null,
) : ActionLayout {

    override fun iterator(): Iterator<ActionLayout> = iterator {
        yield(this@ScopeCall)
        body?.also { yieldAll(it) }
    }

    override fun generate(input: String): String = """
        ${kind.fqName} {
            ${(body?.generate(input) ?: TodoStub.generate())}
        }
    """.trimIndent()

    override fun inferOwnType(
        input: String,
        fresh: () -> String,
        ports: MutableMap<String, Pair<String, String>>,
        scope: MutableMap<String, String>,
        observe: ActionLayout.TypeObserver,
    ): String {
        // The lambda takes no parameter, so the body reads the enclosing `input` from scope.
        val bodyType = body?.inferType(input, fresh, ports, scope, observe)
        return when (kind.returns) {
            ScopeKind.Returns.Nothing -> TYPE_NOTHING
            ScopeKind.Returns.BlockResult -> bodyType ?: TYPE_NOTHING
        }
    }

    companion object : ActionLayout.ExpressionParser<ScopeCall> {
        override fun parse(expression: Expr): Result<ScopeCall> = runCatching {
            // Fully qualified as generated, or imported as people and agents write it.
            val call = checkNotNull(expression.topLevelCall) { "not a call expression" }
            val signature = checkNotNull(call.signature) { "callee did not resolve to a Kotlin function" }
            val kind = checkNotNull(ScopeKind.of(signature)) { "${signature.fqName} is not a scope-call shape" }
            call.arguments
                .also { check(it.size == 1) { "selector should have only one argument" } }
                .single()
                .let { checkNotNull(it as? Lambda) { "the single argument should be a lambda" } }
                .let { checkNotNull(it.singleReturnExpression) { "lambda body should be a single return expression" } }
                .let { ActionLayout.parse(it) }
                .getOrThrow()
                .let { ScopeCall(kind, it) }
        }.recoverCatching {
            throw Exception("failed to parse ${ScopeCall::class.qualifiedName}", it)
        }
    }
}

/**
 * The node kind a [ScopeCall] stands for, inferred from a library function's signature (design.md
 * D9). Two kinds of the same function are equal, so a kind discovered on the classpath and one
 * recovered from a parsed call site compare equal.
 */
data class ScopeKind(
    /** The function's Kotlin FQN; generated code calls it fully qualified (design.md D6). */
    val fqName: String,
    val returns: Returns,
) {
    /** The name shown on the diagram: the function's simple name. */
    val label: String get() = fqName.substringAfterLast('.')

    enum class Returns {
        /** Declared `Nothing`: the call never completes normally (e.g. `whileActive`). */
        Nothing,

        /** Returns whatever its block returns: `fun <T> f(block: () -> T): T`. */
        BlockResult,
    }

    companion object {
        /**
         * Kotlin's own standard library is language-construct territory, modelled by the built-in
         * nodes (e.g. [Passing] owns `run { }`), so it never contributes library node kinds.
         */
        private const val KOTLIN_STDLIB_PREFIX = "kotlin."

        /**
         * The scope-call shape: a public, top-level, non-extension `inline` function outside the Kotlin
         * stdlib, with exactly one value parameter of a no-argument function type, returning
         * either `Nothing` or that lambda's own type-parameter result. Anything else is null.
         */
        fun of(signature: FunctionSignature): ScopeKind? {
            if (!signature.isPublic || !signature.isInline || !signature.isTopLevel || signature.isExtension) return null
            if (signature.fqName.startsWith(KOTLIN_STDLIB_PREFIX)) return null
            val block = signature.valueParameters.singleOrNull()?.type as? TypeShape.Function ?: return null
            if (block.parameterCount != 0) return null
            val returns = when (val returnType = signature.returnType) {
                TypeShape.Nothing -> Returns.Nothing
                is TypeShape.TypeParameter ->
                    if (block.returnType == returnType) Returns.BlockResult else return null
                else -> return null
            }
            return ScopeKind(signature.fqName, returns)
        }
    }
}
