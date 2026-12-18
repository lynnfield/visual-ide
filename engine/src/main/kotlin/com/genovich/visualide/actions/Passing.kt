package com.genovich.visualide.actions

import com.genovich.visualide.analysis.Call
import com.genovich.visualide.analysis.Expr
import com.genovich.visualide.analysis.ExprStmt
import com.genovich.visualide.analysis.Lambda
import com.genovich.visualide.analysis.Opaque
import com.genovich.visualide.analysis.Reference
import com.genovich.visualide.analysis.Stmt
import com.genovich.visualide.analysis.ValStmt
import com.genovich.visualide.analysis.nestedPortCalls

data class Passing(
    val body: List<ActionLayout> = emptyList(),
    /**
     * The names the code gave its steps (`val next = …`), by position; null or missing means the
     * positional `stepN`. Empty for canonical code, so a hand-built `Passing(steps)` equals a parsed
     * one. A later [Ref] reads a step by this name. Build through [of] to keep it normalized.
     */
    val bindings: List<String?> = emptyList(),
) : ActionLayout {

    /** Step [index]'s name: the code's own, or `stepN`. */
    fun nameOf(index: Int): String = bindings.getOrNull(index) ?: defaultName(index)

    override fun iterator(): Iterator<ActionLayout> = iterator {
        yield(this@Passing)
        body.forEach { yieldAll(it) }
    }

    /**
     * Named SSA `val`s (design.md §2.7), not a `.let{}` chain — each step is bound to its own
     * `stepN` before the next runs, so intermediates can be reused (the H6 target this rung
     * validates). Wrapped in `run { }` so the whole pipeline stays the single expression
     * [ActionLayout.generate]'s contract expects. `stepN` is positional, not a user-authored node
     * id — per-node naming is a future UI feature (design.md §2.7 wants "node id = val name"),
     * out of scope here.
     */
    override fun generate(input: String): String = body
        .takeIf { it.isNotEmpty() }
        ?.let { steps ->
            val stepNames = steps.indices.map { nameOf(it) }
            val valDeclarations = steps.mapIndexed { index, layout ->
                val previousValue = if (index == 0) input else stepNames[index - 1]
                "    val ${stepNames[index]} = ${layout.generate(previousValue)}"
            }
            (valDeclarations + "    ${stepNames.last()}")
                .joinToString(separator = "\n", prefix = "run {\n", postfix = "\n}")
        }
        ?: TodoStub.generate()

    /**
     * Also records each step's type into [scope] under its `stepN` [generate] name — otherwise a
     * later [Ref] naming an earlier step (not just the immediately-preceding one, already carried
     * by the fold's own accumulator) could never recover a real type. See [ActionLayout.inferType].
     */
    override fun inferOwnType(
        input: String,
        fresh: () -> String,
        ports: MutableMap<String, Pair<String, String>>,
        scope: MutableMap<String, String>,
        observe: ActionLayout.TypeObserver,
    ): String = body.foldIndexed(input) { index, previousType, layout ->
        layout.inferType(previousType, fresh, ports, scope, observe)
            .also { stepType -> scope[nameOf(index)] = stepType }
    }

    companion object : ActionLayout.ExpressionParser<Passing> {
        /** The Kotlin FQN, never UAST's JVM facade name `kotlin.StandardKt.run` (see [Expr]). */
        const val RUN_FQN = "kotlin.run"

        override fun parse(expression: Expr): Result<Passing> = runCatching {
            checkNotNull(expression as? Call) { "not a call expression" }
                .also { check(it.methodName == "run") { "should be named `run`" } }
                .also { check(it.resolvedQualifiedName == RUN_FQN) { "name should be $RUN_FQN" } }
                .arguments
                .also { check(it.size == 1) { "run should have exactly one argument" } }
                .single()
                .let { checkNotNull(it as? Lambda) { "the single argument should be a lambda" } }
                .statements
                .let { parseBlock(it) }
                .let { it as? Passing ?: Passing(listOf(it)) }
        }.recoverCatching {
            throw Exception("failed to parse ${Passing::class.qualifiedName}", it)
        }

        fun defaultName(index: Int) = "step${index + 1}"

        /**
         * [first], then [then] on its result: how a nested call reads (`f(g(x))` is `g`, then `f`).
         * An unnamed sequence is extended rather than nested, so it reads like the steps written out.
         */
        fun then(first: ActionLayout, then: ActionLayout): Passing =
            // `listOf(then)`: a node is itself an Iterable of its subtree, so `body + then` would splice it in.
            if (first is Passing && first.bindings.isEmpty()) of(first.body + listOf(then)) else of(listOf(first, then))

        /**
         * A call's single [argument] as the step before the call, or null for a constant (a
         * literal, `Unit`). A name is a [Ref] step, which [flowing] later drops where it is the
         * value flowing in anyway. Anything else
         * that doesn't parse is an error, not a silent "value flowing in": an operator or a
         * constructor the model can't read would vanish from the flow, and a port call in it with them.
         */
        fun argumentStep(argument: Expr): ActionLayout? {
            if (argument is Reference && (argument.resolvedQualifiedName == UNIT || argument.sourceText == "Unit")) return null
            val parsed = ActionLayout.parse(argument)
            // A name stays a [Ref] here: the whole definition's [flowing] pass drops it where it
            // names the value already flowing in, and keeps it where it reaches back (`post.id` after
            // `showArticle(…)` in a block that started from `post`).
            parsed.getOrNull()?.let { return it }
            argument.nestedPortCalls.firstOrNull()?.let { nested ->
                throw Exception(
                    "its argument `${argument.sourceText}` calls the port `${nested.receiver?.sourceText}` but doesn't fit the shape: bind its parts as steps of their own",
                    parsed.exceptionOrNull(),
                )
            }
            if (argument is Reference || argument.isLiteral) return null
            throw Exception(
                "its argument `${argument.sourceText}` doesn't fit the shape: bind it as a `val` of its own (or move it into a port) and pass the name",
                parsed.exceptionOrNull(),
            )
        }

        private const val UNIT = "kotlin.Unit"

        /** A constant (`42`, `"x"`, `true`, `null`): a value, not a step. */
        private val Expr.isLiteral: Boolean
            get() = this is Opaque && LITERAL.matches(sourceText.trim())

        private val LITERAL = Regex("""-?[0-9][0-9_]*(\.[0-9_]+)?[fFdDlLuU]*|"[^"$]*"|'.'|true|false|null""")

        /** A [Passing] whose [bindings] keep only the names that differ from `stepN`. */
        fun of(steps: List<ActionLayout>, names: List<String?> = emptyList()): Passing {
            val bindings = steps.indices.map { i -> names.getOrNull(i)?.takeIf { it != defaultName(i) } }
            return Passing(steps, bindings.dropLastWhile { it == null })
        }

        /**
         * A block of statements, as code writes it in a `run { }`, a loop step, a race branch or a
         * `when` arm: one expression is that expression's node; several are a sequence whose steps
         * are the statements in order. `val x = …` names its step `x`; a bare statement
         * (`article(next.first)`) is a step whose result nobody reads. A trailing reference to the
         * last `val` is the canonical `run { val step1 = …; step1 }` ending and adds no step.
         */
        fun parseBlock(statements: List<Stmt>): ActionLayout {
            check(statements.isNotEmpty()) { "the block is empty" }
            (statements.singleOrNull() as? ExprStmt)?.let { only ->
                return checkNotNull(ActionLayout.parse(only.expr).getOrThrow()) { "failed to convert `${only.sourceText}` to an ActionLayout" }
            }
            val last = statements.last()
            val previousName = (statements.getOrNull(statements.size - 2) as? ValStmt)?.name
            val trailingRef = last is ExprStmt && previousName != null &&
                (last.expr as? Reference)?.resolvedName == previousName
            val stepStatements = if (trailingRef) statements.dropLast(1) else statements
            val steps = stepStatements.map { statement ->
                val expr = when (statement) {
                    is ValStmt -> statement.initializer
                    is ExprStmt -> statement.expr
                }
                checkNotNull(ActionLayout.parse(expr).getOrThrow()) { "failed to convert `${statement.sourceText}` to an ActionLayout" }
            }
            return of(steps, stepStatements.map { (it as? ValStmt)?.name })
        }
    }
}
