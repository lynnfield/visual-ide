package com.genovich.visualide.actions

import com.genovich.visualide.analysis.Expr
import com.genovich.visualide.analysis.FunctionSignature
import com.genovich.visualide.analysis.Lambda
import com.genovich.visualide.analysis.TypeShape
import com.genovich.visualide.analysis.singleReturnExpression
import com.genovich.visualide.analysis.topLevelCall
import com.genovich.visualide.types.TYPE_NOTHING

/**
 * design.md §1.4's **Loop** operator, never ending: a library state loop such as the real
 * `com.genovich.components.updateLoop(initial) { state -> … }`. Each iteration's [body] runs on the
 * current `state`, and whatever it returns is the next state (the ↺ feedback edge). The loop never
 * returns; a screen that stays up until something outside cancels it is written this way.
 *
 * The exitable sibling is [StateLoop]. Like it, nothing here names a library: [kind] is inferred
 * from the signature shape `inline fun <S> f(initial: S, step: (S) -> S): Nothing`.
 */
data class EndlessLoop(
    val kind: EndlessLoopKind,
    val body: ActionLayout? = null,
) : ActionLayout {

    override fun iterator(): Iterator<ActionLayout> = iterator {
        yield(this@EndlessLoop)
        body?.also { yieldAll(it) }
    }

    override fun generate(input: String): String = """
        |${kind.fqName}($input) { $STATE_NAME ->
        |    ${(body?.generate(STATE_NAME) ?: TodoStub.generate()).replace("\n", "\n    ")}
        |}
    """.trimMargin()

    override fun inferOwnType(
        input: String,
        fresh: () -> String,
        ports: MutableMap<String, Pair<String, String>>,
        scope: MutableMap<String, String>,
        observe: ActionLayout.TypeObserver,
    ): String {
        val outerState = scope.put(STATE_NAME, input)
        body?.inferType(input, fresh, ports, scope, observe)
        if (outerState != null) scope[STATE_NAME] = outerState else scope.remove(STATE_NAME)
        return TYPE_NOTHING
    }

    companion object : ActionLayout.ExpressionParser<EndlessLoop> {
        /** The step lambda's parameter, the same fixed name as [StateLoop]'s. */
        const val STATE_NAME = StateLoop.STATE_NAME

        override fun parse(expression: Expr): Result<EndlessLoop> = runCatching {
            val call = checkNotNull(expression.topLevelCall) { "not a call expression" }
            val signature = checkNotNull(call.signature) { "callee did not resolve to a Kotlin function" }
            val kind = checkNotNull(EndlessLoopKind.of(signature)) { "${signature.fqName} is not an endless-loop shape" }
            check(call.arguments.size == 2) { "an endless loop takes the initial state and a step lambda" }
            val step = checkNotNull(call.arguments[1] as? Lambda) { "the step should be a lambda" }
            // `{ state -> … }` as generated; a step that ignores the state may leave it implicit.
            check(step.parameterNames == listOf(STATE_NAME) || step.parameterNames.isEmpty()) { "the step lambda should be `{ $STATE_NAME -> … }`" }
            val body = checkNotNull(step.singleReturnExpression) { "step body should be a single expression" }
                .let { ActionLayout.parse(it) }
                .getOrThrow()
            EndlessLoop(kind, body)
        }.recoverCatching {
            throw Exception("failed to parse ${EndlessLoop::class.qualifiedName}", it)
        }
    }
}

/** The node kind an [EndlessLoop] stands for, inferred from a library signature (design.md D9). */
data class EndlessLoopKind(val fqName: String) {
    val label: String get() = fqName.substringAfterLast('.')

    companion object {
        private const val KOTLIN_STDLIB_PREFIX = "kotlin."

        /**
         * `inline fun <S> f(initial: S, step: (S) -> S): Nothing`, public, top-level, outside the Kotlin
         * stdlib. Anything else is null.
         */
        fun of(signature: FunctionSignature): EndlessLoopKind? {
            if (!signature.isPublic || !signature.isInline || !signature.isTopLevel || signature.isExtension) return null
            if (signature.fqName.startsWith(KOTLIN_STDLIB_PREFIX)) return null
            if (signature.returnType != TypeShape.Nothing) return null
            val (initial, step) = signature.valueParameters.takeIf { it.size == 2 } ?: return null
            val state = initial.type as? TypeShape.TypeParameter ?: return null
            val stepType = step.type as? TypeShape.Function ?: return null
            if (stepType.parameterCount != 1 || stepType.returnType != state) return null
            return EndlessLoopKind(signature.fqName)
        }
    }
}
