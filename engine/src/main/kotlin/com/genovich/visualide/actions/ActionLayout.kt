package com.genovich.visualide.actions

import com.genovich.visualide.analysis.Expr

/**
 * A node of the diagram model: an immutable value (an edit builds a new tree), with no UI and no
 * host in it. The IntelliJ plugin renders it (`ui/NodeViews.kt`); the headless engine
 * (`engine-standalone/`) never does.
 */
interface ActionLayout : Iterable<ActionLayout> {

    fun generate(input: String): String

    /**
     * Structural type inference (design doc rung 1 / H2). Given the [input] type expression,
     * returns this node's output type expression, recording each leaf port's `<in, out>` types
     * into [ports] (keyed by port name; first occurrence wins). [fresh] mints unique
     * type-variable names. [scope] is the rung-5 addition backing [Ref] (design.md §2.5): every
     * named value reachable at this point in the body — the composite's own `input` (seeded by
     * [ActionDefinition.signature]) plus each `Passing` step's `stepN` — mapped to its inferred
     * type, so `Ref("someName")` can recover a real type instead of guessing. Nodes that don't
     * introduce or consume named values (most of them) just thread it through unchanged.
     */
    fun inferType(
        input: String,
        fresh: () -> String,
        ports: MutableMap<String, Pair<String, String>>,
        scope: MutableMap<String, String>,
    ): String

    /**
     * Matches this node's own generated shape against the engine's expression IR (design.md §4.5,
     * D12) — never UAST/PSI directly. [com.genovich.visualide.analysis.KotlinAnalysis] is the sole
     * adapter that builds an [Expr] tree; every node parser downstream of it is host-agnostic.
     */
    fun interface ExpressionParser<out T : ActionLayout?> {
        fun parse(expression: Expr): Result<T>
    }

    companion object {
        /**
         * Every node parser, tried in turn. Exactly one must match: zero or several matches are
         * both errors (an ambiguous grammar is a bug). Plain sequential code on the calling
         * thread: the parsers are pure and cheap, and the old `async(Dispatchers.Default)` race
         * inside IntelliJ's `runBlockingCancellable` threw headless and, with plain `runBlocking`,
         * deadlocked once the tree nested deeper than the pool had workers
         * (`docs/spike-headless-parse.md`, finding 1).
         */
        private val parsers: List<ExpressionParser<ActionLayout?>> = listOf(
            Action,
            ScopeCall,
            StateLoop,
            Construct,
            Passing,
            TodoStub,
            Ref,
            Tuple,
            Branch,
        )

        fun parse(expression: Expr): Result<ActionLayout?> = runCatching {
            val (success, fails) = parsers.map { it.parse(expression) }.partition { it.isSuccess }

            when (success.size) {
                0 -> throw Exception("failed to parse as anything").also { exception ->
                    fails.forEach { exception.addSuppressed(it.exceptionOrNull()) }
                }

                1 -> success.single().getOrThrow()

                else -> throw Exception("parsed several layouts").also { exception ->
                    success.forEach { result ->
                        val name = result.getOrThrow()?.let { it::class }?.qualifiedName
                        exception.addSuppressed(Exception("$name was parsed"))
                    }
                    fails.forEach { exception.addSuppressed(it.exceptionOrNull()) }
                }
            }
        }.recoverCatching { throw Exception("while parsing ${expression.sourceText}", it) }
    }
}