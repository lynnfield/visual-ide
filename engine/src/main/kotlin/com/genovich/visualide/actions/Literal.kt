package com.genovich.visualide.actions

import com.genovich.visualide.analysis.Expr
import com.genovich.visualide.analysis.Opaque
import com.genovich.visualide.analysis.QualifiedCall
import com.genovich.visualide.analysis.Reference

/**
 * A constant (M6): `Unit`, `42`, `"text"`, `true`, `null`. A step that ignores the value flowing in,
 * as a port call's argument (`getSelectedTopics(Unit)`) or a case's value (`OneOf.First(Unit)`).
 * Before it, a constant argument read as "the value flowing in", so the flow fed the port the
 * previous step's value and a recorded run diverged at the first such call.
 *
 * `Unit` generates fully qualified, `kotlin.Unit`; other constants as written.
 */
data class Literal(val text: String) : ActionLayout {

    override fun iterator(): Iterator<ActionLayout> = iterator { yield(this@Literal) }

    override fun generate(input: String): String = text

    override fun inferOwnType(
        input: String,
        fresh: () -> String,
        ports: MutableMap<String, Pair<String, String>>,
        scope: MutableMap<String, String>,
        observe: ActionLayout.TypeObserver,
    ): String = when {
        text == UNIT -> UNIT
        text == "true" || text == "false" -> "kotlin.Boolean"
        text.startsWith('"') -> "kotlin.String"
        text.startsWith('\'') -> "kotlin.Char"
        text.endsWith('L') -> "kotlin.Long"
        text.toIntOrNull() != null -> "kotlin.Int"
        text.toDoubleOrNull() != null -> "kotlin.Double"
        else -> fresh()
    }

    companion object : ActionLayout.ExpressionParser<Literal> {
        const val UNIT = "kotlin.Unit"

        private val CONSTANT = Regex("""-?[0-9][0-9_]*(\.[0-9_]+)?[fFdDlLuU]*|"[^"$]*"|'.'|true|false|null""")

        /** `Unit` / `kotlin.Unit`, or a constant the IR keeps as [Opaque] text. */
        fun of(expression: Expr): Literal? = when {
            expression is Reference && (expression.resolvedQualifiedName == UNIT || expression.sourceText == "Unit") -> Literal(UNIT)
            expression is QualifiedCall && expression.sourceText == UNIT -> Literal(UNIT)
            expression is Opaque && expression.calls.isEmpty() && CONSTANT.matches(expression.sourceText.trim()) ->
                Literal(expression.sourceText.trim())
            else -> null
        }

        override fun parse(expression: Expr): Result<Literal> = runCatching {
            checkNotNull(of(expression)) { "not a constant" }
        }.recoverCatching {
            throw Exception("failed to parse ${Literal::class.qualifiedName}", it)
        }
    }
}
