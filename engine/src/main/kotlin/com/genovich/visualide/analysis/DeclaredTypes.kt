package com.genovich.visualide.analysis

/**
 * The types a composite `Action` class declares in its own source (M4, real port types): its type
 * parameters, the `Action<In, Out>` it extends, and each constructor port: an `Action<In, Out>`, or
 * anything else a flow can call and wait for (`suspend (In) -> Out`), see [nonActionPorts].
 * Every type is Kotlin source text with classes fully qualified and type parameters bare
 * (`kotlin.Pair<kotlin.Int, T1>`), so the same class reads the same written with imports or without.
 *
 * Structural inference ([com.genovich.visualide.actions.ActionDefinition.signature]) starts from
 * these, so a class written with concrete types keeps them through `generate` and the graph, and a
 * class written as `Input`, `T1`…`Tn` reads exactly as before.
 */
data class DeclaredTypes(
    val typeParameters: List<String>,
    val inputType: String,
    val outputType: String,
    /** Ports in constructor order, each mapped to its `Action`'s input and output types. */
    val ports: Map<String, Pair<String, String>>,
    /**
     * The [ports] whose own type isn't `Action` or `ActionBase`: a `suspend` function type, or a type
     * with a `suspend operator fun invoke`. They read like any port, but code generated for the class
     * passes `Action`s, which these don't accept.
     */
    val nonActionPorts: Set<String> = emptySet(),
)
