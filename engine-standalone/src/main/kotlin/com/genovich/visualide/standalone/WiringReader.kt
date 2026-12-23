package com.genovich.visualide.standalone

import com.genovich.visualide.actions.Show
import com.genovich.visualide.graph.FlowGraph
import com.intellij.psi.PsiElement
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtDestructuringDeclaration
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectLiteralExpression
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import java.util.IdentityHashMap

/**
 * What each port of a flow is handed, read from the code that wires the app
 * (`ManageItems(createItem = CreateItem(…), pick = Show(…))`): another flow, which lets the viewer
 * unfold a call in place (docs/graph-json.md, "Wiring"), or the library's `Show`, which makes the port a
 * T-function (docs/port-types.md).
 *
 * It follows expressions by name, over syntax alone: wiring often sits in a module the Analysis API
 * can't open here (a wasmJs app's `main.kt`, docs/multiplatform.md). It sees through wiring functions
 * (their arguments bound to their parameters), local `val`s and functions, `Pair`s of a flow and its UI
 * state (the flow is the first), `::invoke`, and lambdas and anonymous `Action`s ending in a call to a
 * flow. `Show(…)` is followed the same way. Something it can't
 * read whose one piece of code is a flow (`remember { … }`, a decorator class) counts as running that
 * flow, and says so ([Target.via]). Whatever else it can't follow is left out, never guessed.
 */
internal class WiringReader(
    /** The flows, by simple class name, each with its ports. */
    private val flows: Map<String, Flow>,
    private val files: List<KtFile>,
    /** How a file is named in the result. */
    private val pathOf: (KtFile) -> String,
) {
    class Flow(val declaration: KtClassOrObject, val ports: Set<String>)

    class Wiring(
        val flows: List<FlowGraph.WiredFlow>,
        /** By flow, the ports handed a `Show` somewhere: the T-functions. */
        val shown: Map<String, Set<String>>,
        /** By flow, the ports handed another flow somewhere. */
        val running: Map<String, Set<String>>,
    )

    private sealed interface Value

    /** What a port ends up calling: the flow with this index, or (null) the library's `Show`. */
    private class Target(val flow: Int?, val via: String?) : Value

    /** A lambda or an anonymous `Action`; [result] is the expression its body comes to. */
    private class Code(val element: KtExpression, val result: KtExpression?, val env: Env) : Value

    /**
     * What the parameters around an expression are bound to. [site] is the call that led into a flow's
     * own wiring function: where the app wires it, rather than the constructor call inside.
     */
    private class Env(val bindings: Map<KtParameter, Value?> = emptyMap(), val site: KtElement? = null)

    private val functions = files.flatMap { it.declarations }.filterIsInstance<KtNamedFunction>()
        .filter { it.receiverTypeReference == null }.groupBy { it.name.orEmpty() }
    private val properties = files.flatMap { it.declarations }.filterIsInstance<KtProperty>().groupBy { it.name.orEmpty() }

    private val classes = files.flatMap { it.declarations }.filterIsInstance<KtClassOrObject>().groupBy { it.name.orEmpty() }
    private val aliases = files.flatMap { it.declarations }.filterIsInstance<KtTypeAlias>().associate { alias ->
        alias.name.orEmpty() to (alias.getTypeReference()?.typeElement as? KtUserType)?.referencedName
    }

    private val instances = LinkedHashMap<FlowGraph.WiredFlow, Int>()
    private val known = IdentityHashMap<Env, IdentityHashMap<KtElement, Value?>>()
    private val running = ArrayDeque<KtElement>()
    private val shownPorts = mutableMapOf<String, MutableSet<String>>()
    private val runningPorts = mutableMapOf<String, MutableSet<String>>()

    fun read(): Wiring {
        val root = Env()
        files.forEach { file ->
            file.collectDescendantsOfType<KtCallExpression> { it.calleeName in flows || it.calleeName in functions }
                .forEach { valueOf(it, root) }
        }
        return Wiring(withoutPartial(instances.keys.toList()), shownPorts, runningPorts)
    }

    // ---- Expressions ----

    private fun valueOf(expression: KtExpression?, env: Env): Value? {
        if (expression == null) return null
        val cache = known.getOrPut(env) { IdentityHashMap() }
        if (cache.containsKey(expression)) return cache[expression]
        if (isRecursive(expression)) return null
        val value = running(expression) { read(expression, env) }
        cache[expression] = value
        return value
    }

    /**
     * Whether [expression] is being read already. Coming back to it through a lambda is fine a few times:
     * a wiring function that builds what its lambda returns can be handed a lambda that calls it again.
     */
    private fun isRecursive(expression: KtExpression): Boolean {
        val last = running.indexOfLast { it === expression }
        return last >= 0 && (running.count { it === expression } >= MAX_REENTRIES || running.drop(last + 1).none { it is KtLambdaExpression || it is KtObjectLiteralExpression })
    }

    private fun <T> running(element: KtElement, read: () -> T): T {
        running.addLast(element)
        return try { read() } finally { running.removeLast() }
    }

    /** What calling [code] comes to. */
    private fun resultOf(code: Code): Value? = running(code.element) { valueOf(code.result, code.env) }

    private fun read(expression: KtExpression, env: Env): Value? = when (expression) {
        is KtParenthesizedExpression -> valueOf(expression.expression, env)
        is KtCallExpression -> call(expression, env)
        is KtLambdaExpression -> Code(expression, resultOf(expression.bodyExpression), env)
        // `object : Action<…>() { override suspend fun invoke(input: …) = … }`
        is KtObjectLiteralExpression -> expression.objectDeclaration.declarations.filterIsInstance<KtNamedFunction>()
            .singleOrNull { it.name == "invoke" }?.let { Code(expression, resultOf(it.bodyExpression), env) }
        is KtNameReferenceExpression -> named(expression.getReferencedName(), expression, env)
        is KtCallableReferenceExpression ->
            if (expression.callableReference.getReferencedName() == "invoke") valueOf(expression.receiverExpression, env) else null
        // `flow to state`: the flow.
        is KtBinaryExpression -> if (expression.operationReference.getReferencedName() == "to") valueOf(expression.left, env) else null
        is KtQualifiedExpression -> when (val selector = expression.selectorExpression) {
            is KtCallExpression -> if (selector.calleeName in RECEIVER_CALLS) valueOf(expression.receiverExpression, env) else valueOf(selector, env)
            is KtNameReferenceExpression -> when {
                selector.getReferencedName() in RECEIVER_PROPERTIES || expression.receiverExpression is KtThisExpression ->
                    valueOf(if (expression.receiverExpression is KtThisExpression) selector else expression.receiverExpression, env)
                else -> null
            }
            else -> null
        }
        else -> null
    }

    /** What [name] stands for at [from]: the nearest declaration outwards, as Kotlin scopes it. */
    private fun named(name: String, from: PsiElement, env: Env): Value? {
        var child = from
        while (true) {
            when (val scope = child.parent ?: return null) {
                is KtBlockExpression -> for (statement in scope.statements.takeWhile { it !== child }.asReversed()) {
                    if (statement is KtProperty && statement.name == name) return valueOf(statement.initializer, env)
                    if (statement is KtDestructuringDeclaration) {
                        val index = statement.entries.indexOfFirst { it.name == name }
                        if (index >= 0) return if (index == 0) valueOf(statement.initializer, env) else null
                    }
                }
                is KtFunctionLiteral -> {
                    scope.valueParameters.forEach { parameter ->
                        if (parameter.name == name) return env.bindings[parameter]
                        if (parameter.destructuringDeclaration?.entries.orEmpty().any { it.name == name }) return null
                    }
                    if (name == "it" && !scope.hasParameterSpecification()) return null
                }
                is KtNamedFunction -> scope.valueParameters.firstOrNull { it.name == name }?.let { return env.bindings[it] }
                is KtClassOrObject -> {
                    scope.primaryConstructorParameters.firstOrNull { it.name == name }?.let { return env.bindings[it] }
                    scope.declarations.filterIsInstance<KtProperty>().firstOrNull { it.name == name }?.let { return property(it, env) }
                }
                is KtFile -> {
                    val candidates = properties[name].orEmpty()
                    return (candidates.firstOrNull { it.containingKtFile === scope } ?: candidates.singleOrNull())?.let { property(it, env) }
                }
            }
            child = child.parent
        }
    }

    private fun property(property: KtProperty, env: Env): Value? =
        valueOf(property.initializer ?: property.delegateExpression ?: property.getter?.let { resultOf(it.bodyExpression) }, env)

    // ---- Calls ----

    private fun call(call: KtCallExpression, env: Env): Value? {
        val name = call.calleeName ?: return null
        if (isShow(name, call)) return Target(flow = null, via = null)
        val flow = flows[name]
        // `fun CreateItem(…) = CreateItem(…)`: inside a flow's own wiring function, the class.
        val inOwnWiring = flow != null && generateSequence<PsiElement>(call) { it.parent }.any { it is KtNamedFunction && it.name == name }
        if (!inOwnWiring) {
            for (function in localFunctions(name, call) + functions[name].orEmpty()) {
                val bindings = bind(function.valueParameters, call, env) ?: continue
                val site = if (flow != null) env.site ?: call else null
                val value = valueOf(resultOf(function.bodyExpression), Env(env.bindings + bindings, site)) ?: continue
                if (value !is Code || value.element !is KtObjectLiteralExpression) return value
                // A decorator written as a function returning an anonymous `Action`.
                runBy(value)?.let { return Target(it.flow, it.via ?: name) }
            }
        }
        if (flow != null) return instance(name, flow, call, env)
        (named(name, call, env) as? Code)?.let { return resultOf(it) }
        return wrapped(name, call, env)
    }

    /** Whether [call] is the library's `Show(…)`: by its full name, or as [call]'s file imports [name]. */
    private fun isShow(name: String, call: KtCallExpression): Boolean {
        val qualified = (call.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression === call }
        if (qualified != null) return "${qualified.receiverExpression.text}.$name" == Show.SHOW_FQN
        val imports = (call.containingFile as KtFile).importDirectives
        val named = imports.firstOrNull { !it.isAllUnder && it.importedName?.asString() == name }
        if (named != null) return named.importedFqName?.asString() == Show.SHOW_FQN
        return name !in classes && name !in functions &&
            imports.any { it.isAllUnder && "${it.importedFqName?.asString()}.$name" == Show.SHOW_FQN }
    }

    private fun instance(name: String, flow: Flow, call: KtCallExpression, env: Env): Value? {
        val arguments = bind(flow.declaration.primaryConstructorParameters, call, env) ?: return null
        val targets = arguments.entries.mapNotNull { (parameter, value) ->
            val port = parameter.name?.takeIf { it in flow.ports } ?: return@mapNotNull null
            runBy(value)?.let { port to it }
        }.toMap()
        val site = env.site ?: call
        val file = site.containingFile as KtFile
        val wired = FlowGraph.WiredFlow(
            definition = name,
            file = pathOf(file),
            line = file.text.substring(0, site.textOffset).count { it == '\n' } + 1,
            ports = targets.mapNotNull { (port, target) -> target.flow?.let { port to it } }.toMap(),
            via = targets.mapNotNull { (port, target) -> target.via?.takeIf { target.flow != null }?.let { port to it } }.toMap(),
        )
        targets.forEach { (port, target) ->
            (if (target.flow == null) shownPorts else runningPorts).getOrPut(name) { mutableSetOf() }.add(port)
        }
        return Target(instances.getOrPut(wired) { instances.size }, via = null)
    }

    /**
     * Something that isn't a flow, handed one: taken to run it, but only when that's the one piece of
     * code it is handed. With more, which of them it runs, and when, is its own logic, not wiring.
     */
    private fun wrapped(name: String, call: KtCallExpression, env: Env): Value? {
        val parameters = classes[name].orEmpty().map { it.primaryConstructorParameters } + functions[name].orEmpty().map { it.valueParameters }
        val declared = parameters.firstNotNullOfOrNull { bind(it, call, env) }
        val code = when {
            declared != null -> declared.filterKeys { it.takesCode }.values.singleOrNull()
            parameters.isNotEmpty() -> null
            // A library's: its only argument, or a trailing lambda (`remember(key) { … }`).
            else -> (call.lambdaArguments.singleOrNull() ?: call.valueArguments.singleOrNull())
                ?.let { valueOf(it.getArgumentExpression(), env) }
        }
        return runBy(code)?.let { Target(it.flow, it.via ?: name) }
    }

    /** Declared as a function or an `Action`, by whatever name the project gives it. */
    private val KtParameter.takesCode: Boolean
        get() = typeReference?.let { type ->
            "->" in type.text || type.collectDescendantsOfType<KtNameReferenceExpression>().any { "Action" in aliased(it.getReferencedName()) }
        } == true

    /** What the typealias [name] stands for, by name; [name] itself when it isn't one. */
    private tailrec fun aliased(name: String, steps: Int = 0): String {
        val next = aliases[name]
        return if (next == null || steps > MAX_ALIASES) name else aliased(next, steps + 1)
    }

    /** What a port given [value] calls. */
    private fun runBy(value: Value?): Target? = when (value) {
        null -> null
        is Target -> value
        is Code -> {
            // `{ item -> editItem(items to item) }` runs editItem; `{ CreateItem(…) }` hands over a flow.
            calledBy(value.result)?.let { called -> through(value) { runBy(valueOf(called, value.env)) } } ?: resultOf(value) as? Target
        }
    }

    /** What [code] calls may itself be code (a decorator around an anonymous `Action`); null when it calls itself. */
    private fun through(code: Code, read: () -> Target?): Target? =
        if (running.any { it === code.element }) null else running(code.element, read)

    /**
     * The `editItem` of `editItem(x)`, `editItem.invoke(x)` and, for a flow paired with its UI state,
     * `editItem.first(x)`; the `Show(flow)` of `Show(flow)(x)`. An `.also { … }` after it changes nothing.
     */
    private fun calledBy(expression: KtExpression?): KtExpression? = when (expression) {
        is KtCallExpression -> expression.calleeExpression?.takeIf { it is KtNameReferenceExpression || it is KtCallExpression }
        is KtQualifiedExpression -> when ((expression.selectorExpression as? KtCallExpression)?.calleeName) {
            in RECEIVER_PROPERTIES -> expression.receiverExpression
            in SCOPE_CALLS -> calledBy(expression.receiverExpression)
            else -> null
        }
        else -> null
    }

    /** [call]'s arguments by parameter, defaults filled in; null when they don't fit [parameters]. */
    private fun bind(parameters: List<KtParameter>, call: KtCallExpression, env: Env): Map<KtParameter, Value?>? {
        val given = LinkedHashMap<KtParameter, KtExpression?>()
        call.valueArguments.forEachIndexed { index, argument ->
            val name = argument.getArgumentName()?.asName?.asString()
            val parameter = when {
                name != null -> parameters.firstOrNull { it.name == name }
                argument in call.lambdaArguments -> parameters.lastOrNull()
                else -> parameters.getOrNull(index) ?: parameters.lastOrNull()?.takeIf { it.isVarArg }
            } ?: return null
            if (parameter in given && !parameter.isVarArg) return null
            given[parameter] = argument.getArgumentExpression()
        }
        if (parameters.any { it !in given && !it.hasDefaultValue() && !it.isVarArg }) return null
        val bound = given.mapValuesTo(LinkedHashMap()) { (_, argument) -> valueOf(argument, env) }
        // A default can read the parameters before it.
        parameters.filter { it !in given }.forEach { bound[it] = valueOf(it.defaultValue, Env(env.bindings + bound, env.site)) }
        return bound
    }

    private fun localFunctions(name: String, from: PsiElement): List<KtNamedFunction> =
        generateSequence(from) { it.parent }.flatMap { scope ->
            when (scope) {
                is KtBlockExpression -> scope.statements
                is KtClassOrObject -> scope.declarations
                else -> emptyList<KtDeclaration>()
            }
        }.filterIsInstance<KtNamedFunction>().filter { it.name == name }.toList()

    /** The expression a body comes to: itself, or a block's last statement. */
    private fun resultOf(body: KtExpression?): KtExpression? = when (body) {
        is KtBlockExpression -> resultOf(body.statements.lastOrNull())
        is KtReturnExpression -> body.returnedExpression
        else -> body
    }

    private val KtCallExpression.calleeName: String?
        get() = (calleeExpression as? KtNameReferenceExpression)?.getReferencedName()?.let { name -> aliased(name).takeIf { it in flows } ?: name }

    // ---- Result ----

    /**
     * Drops what adds nothing: a wiring function read on its own knows less than the same function
     * read where the app calls it.
     */
    private fun withoutPartial(all: List<FlowGraph.WiredFlow>): List<FlowGraph.WiredFlow> {
        fun covers(other: Int, one: Int): Boolean = other == one || all[other].definition == all[one].definition &&
            all[one].ports.all { (port, target) -> all[other].ports[port]?.let { covers(it, target) } == true }

        val kept = all.indices.toMutableSet()
        while (true) {
            val used = kept.flatMapTo(mutableSetOf()) { all[it].ports.values }
            val extra = kept.lastOrNull { one -> one !in used && (all[one].ports.isEmpty() || kept.any { it != one && covers(it, one) }) } ?: break
            kept.remove(extra)
        }
        val order = kept.sorted()
        return order.map { index -> all[index].copy(ports = all[index].ports.mapValues { order.indexOf(it.value) }) }
    }

    private companion object {
        const val MAX_REENTRIES = 3
        const val MAX_ALIASES = 20
        val SCOPE_CALLS = setOf("also", "apply")
        val RECEIVER_CALLS = SCOPE_CALLS + "to"
        val RECEIVER_PROPERTIES = setOf("first", "invoke")
    }
}
