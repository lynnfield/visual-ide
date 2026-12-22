package com.genovich.visualide.actions

import com.genovich.visualide.analysis.Call
import com.genovich.visualide.analysis.Expr
import com.genovich.visualide.analysis.QualifiedCall
import com.genovich.visualide.analysis.TypeShape
import com.genovich.visualide.types.TYPE_NOTHING

/**
 * design.md §2.5's **Copy** value-plumbing node: a value with some of its fields replaced,
 * `form.copy(link = updateLink(form.link))`.
 *
 * Like a [Tuple]'s two, the [source] and every field's new value are computed from the *same*
 * incoming value, so the source keeps its name as a [Ref] even where it is the value flowing in.
 */
data class Copy(
    val source: ActionLayout?,
    val fields: List<Field>,
) : ActionLayout {

    data class Field(val name: String, val value: ActionLayout?)

    override fun iterator(): Iterator<ActionLayout> = iterator {
        yield(this@Copy)
        source?.also { yieldAll(it) }
        fields.forEach { field -> field.value?.also { yieldAll(it) } }
    }

    override fun generate(input: String): String =
        "${source?.generate(input) ?: TodoStub.generate()}.$METHOD(" +
            fields.joinToString { "${it.name} = ${it.value?.generate(input) ?: TodoStub.generate()}" } + ")"

    /** A copy has its source's type; the fields only have to be walked for their ports. */
    override fun inferOwnType(
        input: String,
        fresh: () -> String,
        ports: MutableMap<String, Pair<String, String>>,
        scope: MutableMap<String, String>,
        observe: ActionLayout.TypeObserver,
    ): String {
        val type = source?.inferType(input, fresh, ports, scope, observe) ?: TYPE_NOTHING
        fields.forEach { it.value?.inferType(input, fresh, ports, scope, observe) }
        return type
    }

    companion object : ActionLayout.ExpressionParser<Copy> {
        const val METHOD = "copy"

        /** By shape: a member `copy` that returns its own class, every argument named, as a data class's is called. */
        override fun parse(expression: Expr): Result<Copy> = runCatching {
            val qualified = checkNotNull(expression as? QualifiedCall) { "not a call on a value" }
            val call = checkNotNull(qualified.selector as? Call) { "not a method call" }
            check(call.methodName == METHOD) { "the method isn't `$METHOD`" }
            val signature = checkNotNull(call.signature) { "`$METHOD` did not resolve" }
            val returned = signature.returnType as? TypeShape.Class
            check(!signature.isExtension && returned != null && signature.fqName == "${returned.fqName}.$METHOD") {
                "`${signature.fqName}` isn't a data class's `$METHOD`"
            }
            check(call.arguments.isNotEmpty()) { "`$METHOD()` changes nothing: pass the value itself" }
            val names = call.arguments.indices.map { i ->
                checkNotNull(call.argumentNames.getOrNull(i)) { "name every field in `${call.sourceText}`: `$METHOD(field = value)`" }
            }
            Copy(
                source = ActionLayout.parse(qualified.receiver).getOrThrow(),
                fields = names.zip(call.arguments) { name, argument ->
                    Field(
                        name,
                        ActionLayout.parse(argument).getOrElse {
                            throw Exception("the new value of `$name`, `${argument.sourceText}`, doesn't fit the shape: bind it as a `val` of its own (or move it into a port) and pass the name", it)
                        },
                    )
                },
            )
        }.recoverCatching {
            throw Exception("failed to parse ${Copy::class.qualifiedName}", it)
        }
    }
}
