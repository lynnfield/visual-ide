package com.genovich.visualide.analysis

/**
 * The engine's own normalized expression IR (design.md §4.5, D12; `docs/implementation-plan.md`
 * Step 4, H5). Node parsers in `com.genovich.visualide.actions` match against these four shapes —
 * the ones the current grammar (leaf calls, `run{}`/library scope calls like `whileActive{}`
 * chains) actually needs — instead of touching UAST/PSI directly. [KotlinAnalysis] is the only
 * adapter that builds an [Expr] tree, so `actions` stays host-agnostic: reusable unchanged if a
 * non-IntelliJ form factor is ever added.
 *
 * Resolution ([resolvedName]/[resolvedQualifiedName]) is computed eagerly by the adapter for every
 * node (mirroring UAST's `tryResolveNamed()`, which is defined for any expression) rather than
 * being scoped to one shape — different node parsers need it off different shapes (a bare
 * [Reference] for a port call's receiver, a [QualifiedCall] for a `.let{}`/FQN-call chain link).
 */
sealed interface Expr {
    /** The original source text, for error messages only (mirrors `UExpression.asSourceString()`). */
    val sourceText: String
    val resolvedName: String?
    val resolvedQualifiedName: String?
}

/** A name reference that doesn't decompose further (a local `val`, a bare property access, …). */
data class Reference(
    override val sourceText: String,
    override val resolvedName: String?,
    override val resolvedQualifiedName: String?,
) : Expr

/**
 * An expression the IR has no shape for (an operator, an `if`, a string template…), kept with the
 * calls found inside it, so a node can still tell that it hides a port call rather than drop it.
 */
data class Opaque(
    override val sourceText: String,
    /** The outermost calls inside it, converted. */
    val calls: List<Expr>,
    override val resolvedName: String? = null,
    override val resolvedQualifiedName: String? = null,
) : Expr

/** `receiver.method(arguments)` or a receiver-less call, e.g. `readGuess(it)`, `TODO()`. */
data class Call(
    override val sourceText: String,
    override val resolvedName: String?,
    override val resolvedQualifiedName: String?,
    val methodName: String?,
    val receiver: Expr?,
    val arguments: List<Expr>,
    /**
     * The resolved callee's declaration shape, when it resolves to a Kotlin function — what
     * library-derived node kinds (e.g. [com.genovich.visualide.actions.ScopeCall]) match on
     * instead of a hardcoded FQN. Null when the call doesn't resolve or isn't a Kotlin function.
     */
    val signature: FunctionSignature? = null,
    /** Each argument's name where the call gives one (`copy(link = x)`), null where it doesn't; empty when the host doesn't say. */
    val argumentNames: List<String?> = emptyList(),
) : Expr

/** `receiver.selector`, e.g. `input.let { … }` or a fully-qualified `com.genovich.components.whileActive { … }`. */
data class QualifiedCall(
    override val sourceText: String,
    override val resolvedName: String?,
    override val resolvedQualifiedName: String?,
    val receiver: Expr,
    val selector: Expr,
) : Expr

/**
 * A lambda argument's body, as an ordered list of statements (design.md §2.7's SSA-like
 * normal form: named `val` bindings in declaration order, ending in a trailing expression —
 * Kotlin/UAST synthesizes an implicit `return` for a lambda's last expression). Empty when the
 * lambda's body couldn't be read as a block at all.
 */
data class Lambda(
    override val sourceText: String,
    val statements: List<Stmt>,
    /** Explicitly declared parameter names, e.g. `["state"]` for `{ state -> … }`; empty for `it`. */
    val parameterNames: List<String> = emptyList(),
    override val resolvedName: String? = null,
    override val resolvedQualifiedName: String? = null,
) : Expr

/** A single statement inside a [Lambda]'s (or a class body's) block. */
sealed interface Stmt {
    /** The original source text, for error messages only. */
    val sourceText: String
}

/** `val [name] = [initializer]` — a single-assignment SSA binding (design.md §2.7). */
data class ValStmt(
    override val sourceText: String,
    val name: String,
    val initializer: Expr,
) : Stmt

/**
 * A bare expression statement: a block's trailing expression (a lambda's implicit return, or a
 * function body's explicit `return`), or a side-effecting call with no result binding.
 */
data class ExprStmt(
    override val sourceText: String,
    val expr: Expr,
) : Stmt

/**
 * The call behind a call to a top-level function or a constructor, written either fully qualified
 * (`pkg.f(…)`, the generated canonical form: a [QualifiedCall] whose selector is the call) or
 * imported (`f(…)`, a bare [Call]) — how people and agents write Kotlin. Whether the callee really
 * is top-level (and not a member or extension called on a value) is the caller's check, on
 * [Call.signature].
 */
val Expr.topLevelCall: Call?
    get() = ((this as? QualifiedCall)?.selector ?: this) as? Call

/** The trailing return expression of a [Lambda] whose body is exactly one statement — the shape
 * every node parser that just needs "the lambda's one expression" (no named vals) wants. */
val Lambda.singleReturnExpression: Expr?
    get() = (statements.singleOrNull() as? ExprStmt)?.expr

/**
 * `when (val [subjectName] = [subjectInitializer]) { is Case1 -> …; is Case2 -> …; … }` —
 * design.md §1.5/D2's exhaustive domain Branch: one labeled arm per named-sealed-type case, in
 * declaration order. [subjectName]/[subjectInitializer] are null when the subject isn't bound to
 * a named `val` (Branch's own canonical form always binds one — see `actions/Branch.kt`).
 */
data class WhenExpr(
    override val sourceText: String,
    val subjectName: String?,
    val subjectInitializer: Expr?,
    val cases: List<WhenCase>,
    override val resolvedName: String? = null,
    override val resolvedQualifiedName: String? = null,
    /** An unbound subject, `when (next) { … }`; null when bound (see [subjectInitializer]) or absent. */
    val subject: Expr? = null,
) : Expr

/**
 * One `is [caseTypeQualifiedName] -> …` arm of a [WhenExpr]. [statements] mirrors [Lambda]'s
 * block shape (named `val`s + a trailing expression) so a case body can grow the same SSA
 * structure a `Passing` pipeline can. [caseTypeQualifiedName] is null when the arm's condition
 * isn't a resolvable `is Type` check.
 */
data class WhenCase(
    val sourceText: String,
    val caseTypeQualifiedName: String?,
    val statements: List<Stmt>,
)

/** The trailing return expression of a [WhenCase] whose body is exactly one statement. */
val WhenCase.singleReturnExpression: Expr?
    get() = (statements.singleOrNull() as? ExprStmt)?.expr

/**
 * Port calls (`port(x)`, an `invoke` on a receiver) anywhere inside this expression's call
 * arguments, receivers and selectors, not inside lambdas. A node that reads one argument as plain
 * data (a port call's input, a [com.genovich.visualide.actions.Construct]'s value) uses it to refuse
 * a nested port call it would otherwise drop without a trace: `f(g(x))` must be two steps.
 */
val Expr.nestedPortCalls: List<Call>
    get() = when (this) {
        is Call -> listOfNotNull(this.takeIf { it.methodName == "invoke" && it.receiver != null }) +
            receiver?.nestedPortCalls.orEmpty() + arguments.flatMap { it.nestedPortCalls }
        is QualifiedCall -> receiver.nestedPortCalls + selector.nestedPortCalls
        is Opaque -> calls.flatMap { it.nestedPortCalls }
        else -> emptyList()
    }
