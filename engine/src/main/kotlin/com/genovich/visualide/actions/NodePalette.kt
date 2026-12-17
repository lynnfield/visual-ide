package com.genovich.visualide.actions

import com.genovich.visualide.analysis.FunctionSignature

/**
 * The library-derived part of the diagram's "add node" menu: every node kind the attached
 * libraries offer, inferred from their function signatures (design.md D9) rather than a list
 * hardcoded in the plugin. Built-in nodes for Kotlin language constructs ([Passing], [Tuple],
 * [Ref], [Branch]) and the leaf [Action] are not part of it — they are always available.
 *
 * Today [ScopeKind], [LoopKind], [EndlessLoopKind] and [RaceKind] are inferred; combinators (an `Action` subclass taking `Action`s) and
 * T-function bindings are the next shapes to add here.
 */
data class NodePalette(
    val scopeKinds: List<ScopeKind>,
    val loopKinds: List<LoopKind> = emptyList(),
    val endlessLoopKinds: List<EndlessLoopKind> = emptyList(),
    val raceKinds: List<RaceKind> = emptyList(),
) {
    companion object {
        val Empty = NodePalette(emptyList())

        /** Classifies [signatures] (typically every top-level function on the classpath). */
        fun of(signatures: Iterable<FunctionSignature>): NodePalette = NodePalette(
            scopeKinds = signatures.mapNotNull { ScopeKind.of(it) }.distinct().sortedBy { it.fqName },
            loopKinds = signatures.mapNotNull { LoopKind.of(it) }.distinct().sortedBy { it.fqName },
            endlessLoopKinds = signatures.mapNotNull { EndlessLoopKind.of(it) }.distinct().sortedBy { it.fqName },
            raceKinds = signatures.mapNotNull { RaceKind.of(it) }.distinct().sortedBy { it.fqName },
        )
    }
}
