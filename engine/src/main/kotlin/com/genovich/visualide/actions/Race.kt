package com.genovich.visualide.actions

import com.genovich.visualide.analysis.Expr
import com.genovich.visualide.analysis.FunctionSignature
import com.genovich.visualide.analysis.Lambda
import com.genovich.visualide.analysis.TypeShape
import com.genovich.visualide.analysis.topLevelCall
import com.genovich.visualide.types.TYPE_NOTHING

/**
 * design.md D13's **Parallel** operator as a race: every branch starts on the same input, the
 * first one to finish wins and the others are cancelled — e.g. the real
 * `com.genovich.components.parallel(input, { … }, { … }, …)`. A screen that waits for one of
 * several user actions is written this way (a card tap, a pull to refresh, Back).
 *
 * Nothing here names a library: [kind] is inferred from the signature shape
 * `fun <I, O> f(input: I, b1: (I) -> O, b2: (I) -> O, vararg more: (I) -> O): O`. Each branch is a
 * lambda; inside it the race's input is `it` (any parameter name parses, like a port call's argument),
 * and its body is one expression or a block of steps.
 */
data class Race(
    val kind: RaceKind,
    val branches: List<ActionLayout?> = listOf(null, null),
    /** Each branch lambda's parameter as written (`{ post -> … }`); missing or [BRANCH_INPUT] is the implicit `it`. */
    val parameterNames: List<String> = emptyList(),
) : ActionLayout {

    fun parameterName(i: Int): String = parameterNames.getOrNull(i) ?: BRANCH_INPUT

    override fun iterator(): Iterator<ActionLayout> = iterator {
        yield(this@Race)
        branches.forEach { branch -> branch?.also { yieldAll(it) } }
    }

    override fun generate(input: String): String = buildString {
        append(kind.fqName).append("(\n")
        append("    ").append(input).append(",\n")
        branches.forEachIndexed { i, branch ->
            val name = parameterName(i)
            val body = (branch?.generate(name) ?: TodoStub.generate()).replace("\n", "\n        ")
            append("    {").append(if (name == BRANCH_INPUT) "" else " $name ->").append("\n        ").append(body).append("\n    },\n")
        }
        append(")")
    }

    /**
     * Every branch gets the race's input; the result is the first branch's type that isn't `Nothing`
     * (the engine has no unification, and a branch that never returns can't win).
     */
    override fun inferOwnType(
        input: String,
        fresh: () -> String,
        ports: MutableMap<String, Pair<String, String>>,
        scope: MutableMap<String, String>,
        observe: ActionLayout.TypeObserver,
    ): String {
        val types = branches.map { it?.inferType(input, fresh, ports, scope, observe) ?: TYPE_NOTHING }
        return types.firstOrNull { it != TYPE_NOTHING } ?: TYPE_NOTHING
    }

    companion object : ActionLayout.ExpressionParser<ActionLayout> {
        /** The branch lambdas' implicit parameter: generated branches read the race's input as `it`. */
        const val BRANCH_INPUT = "it"

        override fun parse(expression: Expr): Result<ActionLayout> = runCatching {
            val call = checkNotNull(expression.topLevelCall) { "not a call expression" }
            val signature = checkNotNull(call.signature) { "callee did not resolve to a Kotlin function" }
            val kind = checkNotNull(RaceKind.of(signature)) { "${signature.fqName} is not a race shape" }
            check(call.arguments.size >= 3) { "a race takes its input and at least two branch lambdas" }
            val lambdas = call.arguments.drop(1).mapIndexed { i, argument ->
                checkNotNull(argument as? Lambda) { "branch ${i + 1} should be a lambda" }
                    .also { check(it.parameterNames.size <= 1) { "branch ${i + 1} should take the race's input only" } }
            }
            val names = lambdas.map { it.parameterNames.singleOrNull() ?: BRANCH_INPUT }
            val race = Race(kind, lambdas.map { Passing.parseBlock(it.statements) }, names.takeIf { n -> n.any { it != BRANCH_INPUT } }.orEmpty())
            // The race's input: a name (usually the value flowing in) runs first, like a port call's argument.
            Passing.argumentStep(call.arguments[0])?.let { Passing.then(it, race) } ?: race
        }.recoverCatching {
            throw Exception("failed to parse ${Race::class.qualifiedName}", it)
        }
    }
}

/** The node kind a [Race] stands for, inferred from a library signature (design.md D9). */
data class RaceKind(val fqName: String) {
    val label: String get() = fqName.substringAfterLast('.')

    companion object {
        private const val KOTLIN_STDLIB_PREFIX = "kotlin."

        /**
         * `fun <I, O> f(input: I, b1: (I) -> O, b2: (I) -> O, …): O`: public, top-level, not an
         * extension, outside the Kotlin stdlib, an input of its own type parameter, then two or more
         * one-argument functions returning the function's result type parameter (the last may be a
         * `vararg`). Inline or not: a race launches coroutines, so it usually isn't.
         */
        fun of(signature: FunctionSignature): RaceKind? {
            if (!signature.isPublic || !signature.isTopLevel || signature.isExtension || signature.isConstructor) return null
            if (signature.fqName.startsWith(KOTLIN_STDLIB_PREFIX)) return null
            val parameters = signature.valueParameters.takeIf { it.size >= 3 } ?: return null
            val input = parameters.first().type as? TypeShape.TypeParameter ?: return null
            val output = signature.returnType as? TypeShape.TypeParameter ?: return null
            if (input == output) return null
            val branches = parameters.drop(1)
            val isBranch = { parameter: FunctionSignature.Parameter ->
                val type = parameter.type.let { type ->
                    // A vararg's type may come as its element or as the array of it.
                    if (parameter.isVararg && type is TypeShape.Class && type.fqName == "kotlin.Array") type.typeArguments.singleOrNull() else type
                }
                type is TypeShape.Function && type.parameterCount == 1 && type.returnType == output
            }
            if (!branches.all(isBranch)) return null
            if (branches.dropLast(1).any { it.isVararg }) return null
            return RaceKind(signature.fqName)
        }
    }
}
