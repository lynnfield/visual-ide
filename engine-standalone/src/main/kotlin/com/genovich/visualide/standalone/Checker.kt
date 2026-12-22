package com.genovich.visualide.standalone

import com.genovich.visualide.graph.FlowGraph
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtLambdaArgument
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtWhenConditionIsPattern
import org.jetbrains.kotlin.psi.KtWhenExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import java.nio.file.Path
import java.nio.file.Paths

/**
 * What the plugin's hook and `check` tool report (M3): the functions-based files of a project, the
 * compiler's errors in them and every `Action` class whose `invoke` body doesn't match the shape,
 * each anchored to a line and column, with a hint for the common ways freely written Kotlin misses
 * the grammar (docs/spike-headless-parse.md's list).
 *
 * "Functions-based files" are the Kotlin files that mention `com.genovich.components`, and those with
 * an `Action` class that reaches it through a typealias of the project's own: compiler
 * errors elsewhere are left out, because the session doesn't run the project's compiler plugins
 * (kotlinx.serialization, Parcelize, ...) and would report their synthesized members as unresolved.
 */
object Checker {

    enum class Kind { COMPILER, SHAPE }

    data class Problem(
        val path: Path,
        /** 1-based. */
        val line: Int,
        /** 1-based. */
        val column: Int,
        val kind: Kind,
        val message: String,
        /** Extra lines: each node parser's reason, for a shape problem's main entry. */
        val details: List<String> = emptyList(),
    )

    data class DefinitionSummary(
        val name: String,
        val path: Path,
        val line: Int,
        val parsed: Boolean,
        /** A leaf: no `Action` ports, its body is plain Kotlin and isn't checked against the shape. */
        val leaf: Boolean,
        val ports: Map<String, Pair<String, String>>,
        val tFunctions: List<String>,
        val drifted: Boolean,
        /** The parsed body as an indented outline, one node per line; null when it didn't parse. */
        val outline: String?,
    )

    data class Report(
        val root: Path,
        val files: List<Path>,
        val definitions: List<DefinitionSummary>,
        val problems: List<Problem>,
    ) {
        val ok: Boolean get() = problems.isEmpty()

        /**
         * Whether an edit of [focus] should be sent back: a problem in that file, or a compiler
         * error anywhere (an edit breaks its callers' build). Another file's shape problem isn't
         * the edit's: it was reported when that file was edited. With no focus, any problem.
         */
        fun blocks(focus: Path?): Boolean {
            val focused = focus?.toAbsolutePath()?.normalize() ?: return !ok
            return problems.any { it.path == focused || it.kind == Kind.COMPILER }
        }

        fun format(): String = buildString {
            val shown = { path: Path -> if (path.startsWith(root)) root.relativize(path).toString() else path.toString() }
            if (ok) {
                append("OK: ${definitions.size} Action ${if (definitions.size == 1) "class" else "classes"} in ${files.size} functions-based ${if (files.size == 1) "file" else "files"}, all in shape, no compiler errors.")
                definitions.filter { it.drifted }.forEach { append("\nnote: ${it.name} no longer matches its @Diagram checksum (edited since generation).") }
                return@buildString
            }
            val compiler = problems.count { it.kind == Kind.COMPILER }
            val shape = problems.count { it.kind == Kind.SHAPE }
            append("${problems.size} ${if (problems.size == 1) "problem" else "problems"} ($compiler compiler, $shape shape):")
            problems.forEach { problem ->
                append("\n${shown(problem.path)}:${problem.line}:${problem.column}: ${problem.kind.name.lowercase()}: ${problem.message}")
                problem.details.forEach { append("\n    ").append(it) }
            }
            if (compiler > 0 && shape > 0) {
                append("\nFix the compiler errors first: an unresolved call also fails the shape check.")
            }
        }
    }

    fun isFunctionsBased(file: KtFile): Boolean = COMPONENTS_PACKAGE in file.text

    fun check(project: StandaloneProject, root: Path, focus: Path? = null): Report {
        val definitions = project.definitions()
        val withDefinitions = definitions.mapTo(HashSet()) { it.file }
        val files = project.files.filter { isFunctionsBased(it) || it in withDefinitions }
        val focused = focus?.toAbsolutePath()?.normalize()
        // The edited file is compiled too, functions-based or not: an edit of the Activity that wires
        // the assembly breaks the build as surely as one of an Action class.
        val compiled = files + project.files.filter { pathOf(it) == focused && it !in files }
        val compilerProblems = compiled.flatMap { file ->
            project.compilerDiagnostics(file).map { diagnostic ->
                val (line, column) = lineColumn(file.text, diagnostic.offset)
                Problem(pathOf(file), line, column, Kind.COMPILER, "${diagnostic.message} [${diagnostic.factoryName}]")
            }
        }
        val shapeProblems = definitions.flatMap { definition ->
            definition.bodyError?.let { shapeProblems(definition.file, definition.declaration, it) }
                ?: inputProblems(definition.file, definition.declaration)
        }
        // Where the compiler already objects, the parsers' reasons are mostly "did not resolve": noise.
        val withCompilerErrors = compilerProblems.mapTo(HashSet()) { it.path }
        val problems = (compilerProblems + shapeProblems.map { if (it.path in withCompilerErrors) it.copy(details = emptyList()) else it })
            .sortedWith(compareBy<Problem>({ it.path != focused }, { it.path.toString() }, { it.kind != Kind.COMPILER }, { it.line }, { it.column }))
        return Report(
            root = root,
            files = files.map { pathOf(it) },
            definitions = definitions.map { summaryOf(it) },
            problems = problems,
        )
    }

    private fun summaryOf(definition: StandaloneProject.Definition): DefinitionSummary {
        val signature = definition.definition.signature()
        val graph = FlowGraph.definitionOf(definition.definition)
        return DefinitionSummary(
            name = definition.definition.name,
            path = pathOf(definition.file),
            line = lineColumn(definition.file.text, definition.declaration.textOffset).first,
            parsed = definition.bodyError == null && definition.definition.body != null,
            leaf = definition.leaf,
            ports = signature.ports,
            tFunctions = definition.definition.portDefaults.keys.toList(),
            drifted = definition.definition.isDrifted,
            outline = if (definition.bodyError == null) outlineOf(graph) else null,
        )
    }

    /** The body as nested `kind label` lines, from the graph JSON's compound nodes. */
    fun outlineOf(graph: FlowGraph.Definition): String? {
        val byId = graph.nodes.associateBy { it.id }
        val root = graph.root?.let(byId::get) ?: return null
        return buildString {
            fun visit(node: FlowGraph.Node, depth: Int) {
                if (isNotEmpty()) append('\n')
                append("  ".repeat(depth))
                node.slot?.let { append(it).append(": ") }
                append(node.kind)
                if (node.label.isNotBlank() && node.label != node.kind) append(' ').append(node.label)
                node.children.mapNotNull(byId::get).forEach { visit(it, depth + 1) }
            }
            visit(root, 0)
        }
    }

    // ---- Shape problems ----

    private fun shapeProblems(file: KtFile, declaration: KtClassOrObject, error: Throwable): List<Problem> {
        val path = pathOf(file)
        val text = file.text
        val invoke = declaration.declarations.filterIsInstance<KtNamedFunction>().firstOrNull { it.name == "invoke" }
        val bodyStart = invoke?.bodyExpression?.textOffset ?: declaration.textOffset

        // The deepest `while parsing <code>` frame is where the grammar stopped matching: every frame
        // above it had a node parser that recognised the outer shape and recursed.
        val chain = deepestChain(error)
        var offset = bodyStart
        chain.forEach { code -> text.indexOf(code, offset).takeIf { it >= 0 }?.let { offset = it } }
        val (line, column) = lineColumn(text, offset)
        val failing = chain.lastOrNull()?.lineSequence()?.first()?.trim()?.let { if (it.length > 80) it.take(77) + "..." else it }
        val main = Problem(
            path = path,
            line = line,
            column = column,
            kind = Kind.SHAPE,
            message = "${declaration.name}.invoke doesn't match the functions-based shape" +
                (failing?.let { " at `$it`" } ?: "") + ": no node parser accepts it.",
            details = parserReasons(error, chain.size),
        )
        val portNames = declaration.primaryConstructorParameters.mapNotNullTo(HashSet()) { it.name }
        val hints = invoke?.let { hintsIn(it, portNames) }.orEmpty().map { (at, hint) ->
            val (hintLine, hintColumn) = lineColumn(text, at)
            Problem(path, hintLine, hintColumn, Kind.SHAPE, hint)
        }
        // A hint on the failing line says it better than nine parsers' reasons.
        val trimmed = if (hints.any { it.line == line }) main.copy(details = emptyList()) else main
        return (listOf(trimmed) + hints).distinctBy { it.line to it.message }
    }

    private const val FRAME = "while parsing "

    /** The `while parsing` codes from the outermost to the deepest frame, along the deepest path. */
    private fun deepestChain(error: Throwable): List<String> {
        var best = emptyList<String>()
        fun walk(t: Throwable, path: List<String>, depth: Int) {
            if (depth > 200) return
            val here = t.message?.takeIf { it.startsWith(FRAME) }?.let { path + it.removePrefix(FRAME) } ?: path
            if (here.size > best.size) best = here
            t.cause?.let { walk(it, here, depth + 1) }
            t.suppressed.forEach { walk(it, here, depth + 1) }
        }
        walk(error, emptyList(), 0)
        return best
    }

    /** Each node parser's reason at the deepest frame: `Passing: should be named `run``. */
    private fun parserReasons(error: Throwable, chainSize: Int): List<String> {
        var deepest: Throwable? = null
        fun walk(t: Throwable, frames: Int, depth: Int) {
            if (depth > 200) return
            val here = if (t.message?.startsWith(FRAME) == true) frames + 1 else frames
            if (here == chainSize && t.message?.startsWith(FRAME) == true && deepest == null) deepest = t
            t.cause?.let { walk(it, here, depth + 1) }
            t.suppressed.forEach { walk(it, here, depth + 1) }
        }
        walk(error, 0, 0)
        val anything = deepest?.cause ?: return emptyList()
        return anything.suppressed.map { parser ->
            val name = parser.message.orEmpty().substringAfterLast('.').substringAfterLast(' ')
            val reason = generateSequence(parser.cause) { it.cause }.lastOrNull()?.message ?: parser.message.orEmpty()
            "$name: ${reason.lineSequence().first()}"
        }
    }

    /**
     * The usual ways freely written Kotlin misses the grammar, found on the PSI so each comes with
     * its own line: what the `functions-based` skill teaches, said where it went wrong.
     */
    private fun hintsIn(invoke: KtNamedFunction, portNames: Set<String>): List<Pair<Int, String>> = buildList {
        invoke.collectDescendantsOfType<KtCallExpression>().forEach {
            val port = (it.calleeExpression as? KtNameReferenceExpression)?.getReferencedName()
            if (port in portNames && it.valueArguments.size > 1) {
                add(it.textOffset to "`$port` is called with ${it.valueArguments.size} inputs, but a port takes one, so the flow can't show the others. Give it one input class.")
            }
        }
        invoke.collectDescendantsOfType<KtBinaryExpression>().forEach {
            when (it.operationReference.getReferencedName()) {
                "to" -> add(it.textOffset to "write the pair as a dot call, `${it.left?.text}.to(${it.right?.text})`, not infix `to`.")
                else -> if (it.operationToken !in KtTokens.ALL_ASSIGNMENTS) add(it.textOffset to "`${it.text}` is an operator expression; the shape has no operator node. Move it into a port (an `Action`), or bind its parts as `val`s.")
            }
        }
        invoke.collectDescendantsOfType<KtIfExpression>().forEach {
            add(it.textOffset to "no `if` in the shape: branch with `when (val branch = ...) { is Case -> ... }` over a sealed type.")
        }
        invoke.collectDescendantsOfType<KtWhenExpression>().forEach { whenExpression ->
            whenExpression.entries.filter { !it.isElse }.forEach { entry ->
                if (entry.conditions.singleOrNull() !is KtWhenConditionIsPattern) {
                    add(entry.textOffset to "one `is Case ->` check per arm (one sealed case each), not `${entry.conditions.joinToString { it.text }}`.")
                }
            }
        }
    }

    // ---- Inputs: parses, but would mean something else ----

    /**
     * A step's input is implicit in the model: a port call, a constructor, a loop's initial state
     * and a `when` subject all take the previous step's value (the enclosing input for the first
     * step), and regeneration writes exactly that. So `compare(step1)` after `val step2 = ...` parses,
     * yet the diagram shows `compare` reading `step2`. Flagged here, on the source, where it parses.
     */
    private fun inputProblems(file: KtFile, declaration: KtClassOrObject): List<Problem> {
        val invoke = declaration.declarations.filterIsInstance<KtNamedFunction>().firstOrNull { it.name == "invoke" } ?: return emptyList()
        val problems = mutableListOf<Pair<Int, String>>()
        invoke.collectDescendantsOfType<KtCallExpression>()
            .filter { it.calleeExpression?.text == "run" }
            .forEach { run ->
                val statements = run.lambdaArguments.singleOrNull()?.getLambdaExpression()?.bodyExpression?.statements.orEmpty()
                var previous: String? = expectedInputOf(run)
                statements.filterIsInstance<KtProperty>().forEach { step ->
                    val initializer = step.initializer
                    val argument = initializer?.let { inputArgumentOf(it) }
                    if (previous != null && argument != null && argument.text != previous && !isConstant(argument)) {
                        problems += argument.textOffset to
                            "this step reads `$previous` (the previous step's value), not `${argument.text}`: each step takes the value before it. " +
                            "To pass `${argument.text}`, re-read it as a step of its own just before this one (`val stepN = ${argument.text}`)."
                    }
                    previous = step.name
                }
            }
        return problems.distinct().map { (offset, message) ->
            val (line, column) = lineColumn(file.text, offset)
            Problem(pathOf(file), line, column, Kind.SHAPE, message)
        }
    }

    /** A constant argument (`Unit`, `42`, `"x"`) is its own `Literal` step, not a read of another value (M6). */
    private fun isConstant(argument: org.jetbrains.kotlin.psi.KtExpression): Boolean =
        argument is org.jetbrains.kotlin.psi.KtConstantExpression ||
            argument is org.jetbrains.kotlin.psi.KtStringTemplateExpression && !argument.hasInterpolation() ||
            argument.text == "Unit" || argument.text == "kotlin.Unit"

    /** The argument that the model treats as the step's input, when the step has one. */
    private fun inputArgumentOf(initializer: org.jetbrains.kotlin.psi.KtExpression): org.jetbrains.kotlin.psi.KtExpression? {
        if (initializer is KtWhenExpression) return initializer.subjectVariable?.initializer ?: initializer.subjectExpression
        val call = when (initializer) {
            is KtCallExpression -> initializer
            is org.jetbrains.kotlin.psi.KtDotQualifiedExpression -> initializer.selectorExpression as? KtCallExpression
            else -> null
        } ?: return null
        val callee = call.calleeExpression?.text
        // `form.copy(link = step1)` reads its fields' values by name, whatever the previous step was.
        if (callee == "copy" && initializer !is KtCallExpression) return null
        if (callee == "to" || callee == "run" || callee == "TODO") return null
        return call.valueArguments.filter { it !is KtLambdaArgument }.singleOrNull()?.getArgumentExpression()
    }

    /** The value a `run { }` block's first step reads: the loop state, the `when` arm's subject, or `invoke`'s parameter. */
    private fun expectedInputOf(run: KtCallExpression): String? {
        val parent = run.parent
        return when {
            parent is org.jetbrains.kotlin.psi.KtWhenEntry -> (parent.parent as? KtWhenExpression)?.subjectVariable?.name
            parent is KtBlockExpression && parent.statements.size == 1 ->
                (parent.parent as? org.jetbrains.kotlin.psi.KtFunctionLiteral)?.valueParameters?.singleOrNull()?.name
            parent is KtNamedFunction -> parent.valueParameters.firstOrNull()?.name
            else -> null
        }
    }

    // ---- Positions ----

    private fun pathOf(file: KtFile): Path = Paths.get(file.virtualFilePath).toAbsolutePath().normalize()

    /** 1-based line and column of [offset] in [text]. */
    fun lineColumn(text: CharSequence, offset: Int): Pair<Int, Int> {
        var line = 1
        var lineStart = 0
        for (i in 0 until offset.coerceIn(0, text.length)) {
            if (text[i] == '\n') {
                line++
                lineStart = i + 1
            }
        }
        return line to (offset - lineStart + 1)
    }

    private const val COMPONENTS_PACKAGE = "com.genovich.components"
}
