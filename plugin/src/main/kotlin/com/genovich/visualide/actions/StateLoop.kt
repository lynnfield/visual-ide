package com.genovich.visualide.actions

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import com.genovich.visualide.analysis.Call
import com.genovich.visualide.analysis.Expr
import com.genovich.visualide.analysis.FunctionSignature
import com.genovich.visualide.analysis.Lambda
import com.genovich.visualide.analysis.QualifiedCall
import com.genovich.visualide.analysis.SealedCase
import com.genovich.visualide.analysis.TypeShape
import com.genovich.visualide.analysis.singleReturnExpression
import com.genovich.visualide.types.TYPE_NOTHING
import com.genovich.visualide.ui.AddNewLayoutButton
import com.genovich.visualide.ui.TextBlock
import com.genovich.visualide.ui.step

/**
 * design.md §1.4's **Loop** operator, exitable: a library state loop such as the real
 * `com.genovich.components.updateLoopUntil(initial) { state -> … }`. Each iteration's [body] runs
 * on the current `state` and must end in a [Construct] of one of the loop's two step-result cases:
 * [LoopKind.again] feeds its value back as the next state (the ↺ feedback edge), [LoopKind.exit]
 * leaves the loop with its value as the loop's result.
 *
 * Like [ScopeCall], nothing here names a library: [kind] is inferred from the signature shape
 * `inline fun <S, R> f(initial: S, step: (S) -> Sum<S, R>): R`, where `Sum` is a sealed class with
 * one case carrying `S` and one carrying `R` — which is exactly how `updateLoopUntil` and `OneOf`
 * are declared, without the plugin knowing either name.
 */
data class StateLoop(
    val kind: LoopKind,
    val body: MutableState<ActionLayout?> = mutableStateOf(null),
) : ActionLayout {
    constructor(kind: LoopKind, body: ActionLayout?) : this(kind, mutableStateOf(body))

    override fun iterator(): Iterator<ActionLayout> = iterator {
        yield(this@StateLoop)
        body.value?.also { yieldAll(it) }
    }

    @Composable
    override fun Render(onRemove: () -> Unit, modifier: Modifier) {
        Column(modifier = modifier.width(IntrinsicSize.Max)) {
            TextBlock(text = "${kind.label} ↺", onRemove = onRemove)
            val paddings = Modifier.padding(horizontal = step)
            body.value?.Render(
                onRemove = { body.value = null },
                modifier = paddings,
            ) ?: AddNewLayoutButton(modifier = paddings, onAdd = body::value::set)
        }
    }

    override fun generate(input: String): String = """
        |${kind.fqName}($input) { $STATE_NAME ->
        |    ${(body.value?.generate(STATE_NAME) ?: TodoStub.generate()).replace("\n", "\n    ")}
        |}
    """.trimMargin()

    /**
     * The state type is the loop's input; the result type is whatever the [LoopKind.exit]
     * [Construct] inside the body wraps (the engine has no unification, so the first exit found
     * wins — see [Construct.inferType]). An inner loop of the same kind doesn't leak its exits out.
     */
    override fun inferType(
        input: String,
        fresh: () -> String,
        ports: MutableMap<String, Pair<String, String>>,
        scope: MutableMap<String, String>,
    ): String {
        val exitKey = Construct.scopeKeyOf(kind.exit)
        val outerExit = scope.remove(exitKey)
        val outerState = scope.put(STATE_NAME, input)

        body.value?.inferType(input, fresh, ports, scope)
        val result = scope.remove(exitKey) ?: TYPE_NOTHING

        outerExit?.let { scope[exitKey] = it }
        if (outerState != null) scope[STATE_NAME] = outerState else scope.remove(STATE_NAME)
        return result
    }

    companion object : ActionLayout.ExpressionParser<StateLoop> {
        /** The step lambda's parameter, fixed so parsing needs no user-chosen name (design.md §2.7). */
        const val STATE_NAME = "state"

        override fun parse(expression: Expr): Result<StateLoop> = runCatching {
            val call = checkNotNull(expression as? QualifiedCall) { "not a qualified call expression" }
                .let { checkNotNull(it.selector as? Call) { "selector should be a call expression" } }
            val signature = checkNotNull(call.signature) { "callee did not resolve to a Kotlin function" }
            val kind = checkNotNull(LoopKind.of(signature)) { "${signature.fqName} is not a state-loop shape" }
            check(call.arguments.size == 2) { "a state loop takes the initial state and a step lambda" }
            val step = checkNotNull(call.arguments[1] as? Lambda) { "the step should be a lambda" }
            check(step.parameterNames == listOf(STATE_NAME)) { "the step lambda should be `{ $STATE_NAME -> … }`" }
            val body = checkNotNull(step.singleReturnExpression) { "step body should be a single expression" }
                .let { ActionLayout.parse(it) }
                .getOrThrow()
            StateLoop(kind, body)
        }.recoverCatching {
            throw Exception("failed to parse ${StateLoop::class.qualifiedName}", it)
        }
    }
}

/** The node kind a [StateLoop] stands for, inferred from a library signature (design.md D9). */
data class LoopKind(
    val fqName: String,
    /** The step-result case that continues with a new state (`OneOf.First` for `updateLoopUntil`). */
    val again: ConstructKind,
    /** The step-result case that ends the loop with a result (`OneOf.Second`). */
    val exit: ConstructKind,
) {
    val label: String get() = fqName.substringAfterLast('.')

    companion object {
        private const val KOTLIN_STDLIB_PREFIX = "kotlin."

        /**
         * `inline fun <S, R> f(initial: S, step: (S) -> Sum<…S…, …R…>): R`, top-level, outside the
         * Kotlin stdlib, where `Sum` is sealed with a case carrying only `S` and a case carrying only
         * `R` (each built from a single-parameter primary constructor). Anything else is null.
         */
        fun of(signature: FunctionSignature): LoopKind? {
            if (!signature.isInline || !signature.isTopLevel || signature.isExtension) return null
            if (signature.fqName.startsWith(KOTLIN_STDLIB_PREFIX)) return null
            val (initial, step) = signature.valueParameters.takeIf { it.size == 2 } ?: return null
            val state = initial.type as? TypeShape.TypeParameter ?: return null
            val result = signature.returnType as? TypeShape.TypeParameter ?: return null
            if (state == result) return null
            val stepType = step.type as? TypeShape.Function ?: return null
            if (stepType.parameterCount != 1) return null
            val sum = stepType.returnType as? TypeShape.Class ?: return null
            val stateSlot = sum.typeArguments.indexOf(state).takeIf { it >= 0 } ?: return null
            val resultSlot = sum.typeArguments.indexOf(result).takeIf { it >= 0 } ?: return null

            fun SealedCase.carriesOnly(slot: Int): Boolean =
                superTypeArguments.size == sum.typeArguments.size &&
                    superTypeArguments.withIndex().all { (index, argument) ->
                        if (index == slot) argument is TypeShape.TypeParameter else argument == TypeShape.Nothing
                    } &&
                    constructorParameter == superTypeArguments[slot]

            val again = sum.sealedCases.singleOrNull { it.carriesOnly(stateSlot) } ?: return null
            val exit = sum.sealedCases.singleOrNull { it.carriesOnly(resultSlot) } ?: return null
            return LoopKind(
                fqName = signature.fqName,
                again = ConstructKind.of(again) ?: return null,
                exit = ConstructKind.of(exit) ?: return null,
            )
        }
    }
}
