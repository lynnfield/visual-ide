package com.genovich.visualide.analysis

/**
 * The engine's normalized view of a library function's *declaration* (design.md D9: a node's
 * descriptor is inferred from the Kotlin signature, not hand-written). Built only by
 * [KotlinAnalysis] — for a call site ([Call.signature]) and for palette discovery
 * ([KotlinAnalysis.discoverTopLevelFunctions]) — so the `actions` package can recognize nodes by
 * the *shape* of whatever libraries are attached, instead of hardcoding their FQNs.
 *
 * Deliberately coarse: just enough shape to classify a function as a node kind (is it inline? does
 * it take exactly one lambda? what does it return relative to that lambda?), not a full type model.
 */
data class FunctionSignature(
    /**
     * The Kotlin FQN, e.g. `com.genovich.components.whileActive` — never the JVM facade name. For a
     * constructor ([isConstructor]), the constructed class's FQN.
     */
    val fqName: String,
    /**
     * Declared `public` (or `protected`, never reachable from a call site here) rather than
     * `internal`/`private`. A library's `internal` functions are public in its bytecode, so only the
     * Kotlin metadata says they're off limits — e.g. `kotlinx.coroutines.internal.loop`, which has
     * the scope-call shape but isn't callable from outside kotlinx.coroutines.
     */
    val isPublic: Boolean,
    val isInline: Boolean,
    val isTopLevel: Boolean,
    val isExtension: Boolean,
    val typeParameters: List<String>,
    val valueParameters: List<Parameter>,
    val returnType: TypeShape,
    /** A class constructor rather than a named function (design.md §2.5's Construct). */
    val isConstructor: Boolean = false,
) {
    /** [isVararg]: a `vararg` parameter, whose [type] the host may give as the element or as its array. */
    data class Parameter(val name: String, val type: TypeShape, val isVararg: Boolean = false)
}

/** A [FunctionSignature] type, reduced to the distinctions node recognition needs. */
sealed interface TypeShape {
    /** `kotlin.Nothing` — the function never returns normally (e.g. an infinite loop). */
    data object Nothing : TypeShape

    /** A reference to one of the declaring function's own type parameters. */
    data class TypeParameter(val name: String) : TypeShape

    /** A function type `(P1, …, Pn) -> R`, suspend or not, without a receiver. */
    data class Function(val parameterCount: Int, val returnType: TypeShape) : TypeShape

    /**
     * A class type with its type arguments. [sealedCases] lists a sealed class's direct
     * subclasses (one level deep, only where node recognition asks for it — e.g. the step result
     * of a state loop), empty otherwise.
     */
    data class Class(
        val fqName: String,
        val typeArguments: List<TypeShape>,
        val sealedCases: List<SealedCase> = emptyList(),
    ) : TypeShape

    /** Anything else, rendered as text (fully qualified where the host can). */
    data class Other(val text: String) : TypeShape
}

/**
 * One direct subclass of a sealed class, as seen from the parent: e.g. `OneOf.First<T>(first: T)`
 * is `SealedCase("…OneOf.First", ["T"], superTypeArguments = [T, Nothing], constructorParameter = T)`.
 */
data class SealedCase(
    val fqName: String,
    val typeParameters: List<String>,
    /** The arguments this case passes to the sealed parent's type parameters. */
    val superTypeArguments: List<TypeShape>,
    /** The type of the primary constructor's single parameter; null unless there is exactly one. */
    val constructorParameter: TypeShape?,
)
