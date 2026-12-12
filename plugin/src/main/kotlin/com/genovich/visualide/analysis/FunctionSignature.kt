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
    /** The Kotlin FQN, e.g. `com.genovich.components.whileActive` — never the JVM facade name. */
    val fqName: String,
    val isInline: Boolean,
    val isTopLevel: Boolean,
    val isExtension: Boolean,
    val typeParameters: List<String>,
    val valueParameters: List<Parameter>,
    val returnType: TypeShape,
) {
    data class Parameter(val name: String, val type: TypeShape)
}

/** A [FunctionSignature] type, reduced to the distinctions node recognition needs. */
sealed interface TypeShape {
    /** `kotlin.Nothing` — the function never returns normally (e.g. an infinite loop). */
    data object Nothing : TypeShape

    /** A reference to one of the declaring function's own type parameters. */
    data class TypeParameter(val name: String) : TypeShape

    /** A function type `(P1, …, Pn) -> R`, suspend or not, without a receiver. */
    data class Function(val parameterCount: Int, val returnType: TypeShape) : TypeShape

    /** Anything else, rendered as text (fully qualified where the host can). */
    data class Other(val text: String) : TypeShape
}
