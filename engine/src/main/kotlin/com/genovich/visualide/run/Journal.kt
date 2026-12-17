package com.genovich.visualide.run

/**
 * A recorded run of one definition (M5, `docs/record-replay.md`): every call it made to its ports,
 * in order, with what went in and what came back. Written by the generated `<Name>Recording.kt` in
 * the analysed project's tests (no runtime library: the recorder is generated code), read by
 * [RunTrace] to find the path the run took through the flow, and by replay to answer T-functions.
 *
 * The journal holds port calls only, never the steps between them: the flow's code is the same
 * every time, so the only thing that can send a run down a different path is a value a port
 * returned. [RunTrace] re-derives everything else from the graph.
 */
data class Journal(
    /** The definition's fully qualified class name, e.g. `specimen.GuessGame`. */
    val definition: String,
    /** What the definition was invoked with, when the recorder saw the invocation. */
    val input: Value? = null,
    /** What it returned, or null when the run didn't finish (cancelled while waiting at a T-function, or threw). */
    val output: Value? = null,
    val calls: List<Call>,
) {
    /** One port call. [output] is null when the call didn't return: then [error] says why, or the run stopped there. */
    data class Call(
        val port: String,
        val input: Value,
        val output: Value? = null,
        /** The exception the port threw (`ClassName: message`), or null. */
        val error: String? = null,
    )

    /**
     * A value as the recorder saw it. Opaque on purpose: the engine never needs the value itself,
     * only enough to pick a branch arm and to compare two runs.
     */
    data class Value(
        /** The runtime class, Kotlin-style fully qualified (`specimen.TooLow`, `kotlin.Pair`); null for `null`. */
        val type: String?,
        /** Its `toString()`. */
        val text: String,
        /** Every supertype of [type] the recorder could see (sealed parents included), for branch matching. */
        val supertypes: List<String> = emptyList(),
        /** A Kotlin expression that rebuilds it, when the recorder could write one (replay uses it). */
        val kotlin: String? = null,
    ) {
        /** Whether this value is an instance of [fqName]. */
        fun isA(fqName: String): Boolean = type == fqName || fqName in supertypes
    }

    companion object {
        const val FORMAT = "visual-ide.journal"
        const val VERSION = 1
    }
}
