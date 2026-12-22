package com.genovich.visualide.run

import com.genovich.visualide.graph.FlowGraph

/**
 * The path a recorded run took through a flow (M5, `docs/record-replay.md`): which node made each
 * recorded port call, how often every node ran, and where the recording and the flow stop agreeing.
 *
 * Nothing is instrumented. The engine walks the flow graph the way the generated code runs it, and
 * takes each port's result from the [Journal] instead of calling it: a port call must be the
 * journal's next call, a `when` takes the arm whose case the recorded value is an instance of, a
 * state loop goes round again or exits on the case its step built. Port results are the only input
 * that can change the path, so the walk lands on the same nodes the real run did.
 *
 * Walking an old journal over changed code is the point of [divergence]: the first port call the
 * new flow would make differently (another port, another input, another arm) is where the change
 * shows up in that run.
 */
data class RunTrace(
    val definition: String,
    val status: Status,
    /** Every recorded call, with the node that made it; only the calls the walk reached. */
    val calls: List<CallSite>,
    /** How many times each node ran (a loop body's nodes once per iteration). */
    val visits: Map<String, Int>,
    /** Where the recording and the flow disagree, when [status] is [Status.Diverged]. */
    val divergence: Divergence? = null,
    /** The node the run was waiting at when the recording ended, when [status] is [Status.Stopped]. */
    val stoppedAt: String? = null,
) {
    enum class Status {
        /** The flow returned, after exactly the recorded calls. */
        Finished,

        /** The recording ends while the flow waits at a port (the run was cancelled there, or the port threw). */
        Stopped,

        /** The flow would do something the recording doesn't show. */
        Diverged,
    }

    data class CallSite(
        /** Index into [Journal.calls]. */
        val index: Int,
        val nodeId: String,
        val port: String,
        val tFunction: Boolean,
        val input: Journal.Value,
        val output: Journal.Value?,
    )

    data class Divergence(
        /** The node where it shows, or null when the flow ended but the recording goes on. */
        val nodeId: String?,
        /** The recorded call it's about, or null when the recording ran out. */
        val callIndex: Int?,
        val reason: String,
    )

    /**
     * A plain-text report for the agent (the `trace_run` tool): each recorded call with the node that
     * made it, T-functions marked, then how the run ended.
     */
    fun format(): String = buildString {
        append("Run of $definition: ${calls.size} recorded call(s) placed on the flow")
        calls.forEach { call ->
            append("\n  #${call.index} ${call.nodeId} ${call.port}")
            if (call.tFunction) append(" [T]")
            append(": ${call.input.text} -> ${call.output?.text ?: "(no result)"}")
        }
        append("\n").append(
            when (status) {
                Status.Finished -> "Finished: the flow returned after exactly the recorded calls."
                Status.Stopped -> "Stopped: the recording ends while the flow waits at $stoppedAt."
                Status.Diverged -> "DIVERGED at ${divergence?.nodeId ?: "the end of the flow"}" +
                    (divergence?.callIndex?.let { " (recorded call #$it)" } ?: "") + ": ${divergence?.reason}"
            },
        )
    }

    companion object {
        /** Loop iterations that consume no recorded call before the walk gives up (a loop with no port in it). */
        private const val MAX_EMPTY_ITERATIONS = 1000

        fun of(definition: FlowGraph.Definition, journal: Journal): RunTrace =
            Walker(definition, journal).run()
    }

    /**
     * The walk is a coroutine (a [sequence]) so a race can run its branches side by side: each port
     * call yields a [Wait] and resumes with the recorded call the driver gave it. Outside a race the
     * driver ([run]) answers each wait with the journal's next call; a race ([race]) collects its
     * branches' waits into one, and hands the answer to the branch it belongs to. A call recorded
     * without a result parks its branch: a losing branch was cancelled there, or the run stopped.
     */
    private class Walker(val definition: FlowGraph.Definition, val journal: Journal) {
        val nodes = definition.nodes.associateBy { it.id }
        val tFunctions = definition.ports.filter { it.tFunction }.mapTo(mutableSetOf()) { it.name }
        val calls = mutableListOf<CallSite>()
        val visits = linkedMapOf<String, Int>()
        var next = 0

        /** A port call waiting for its recorded call: the node, the port, and what the walk knows of its input. */
        class Port(val node: FlowGraph.Node, val port: String, val input: V)

        /**
         * What a walk waits for: one of [ports] to be the journal's next call ([answered] says which,
         * with [index]), or nothing more ([ports] empty: every branch is parked, at [parkedAt]).
         */
        class Wait(val ports: List<Port>, val parkedAt: Port? = null) {
            var answered: Port? = null
            var index: Int = -1
        }

        fun run(): RunTrace {
            val root = definition.root
                ?: return result(Status.Diverged, divergence = Divergence(null, null, definition.error ?: "the definition has no body"))
            val input = journal.input?.let(V::Recorded) ?: V.Unknown
            return try {
                val walk = sequence<Wait> { walk(root, input, mapOf(FlowGraph.DEFINITION_INPUT to input)) }.iterator()
                while (walk.hasNext()) {
                    val wait = walk.next()
                    val parked = wait.parkedAt
                    if (wait.ports.isEmpty()) throw Stop(parked?.node?.id ?: root, parked?.port ?: "")
                    answer(wait)
                }
                when {
                    next < journal.calls.size -> result(
                        Status.Diverged,
                        divergence = Divergence(null, next, "the flow returns here, but the recording goes on with ${journal.calls.size - next} more call(s), next `${journal.calls[next].port}`"),
                    )
                    else -> result(Status.Finished)
                }
            } catch (stop: Stop) {
                if (journal.output != null) {
                    result(Status.Diverged, divergence = Divergence(stop.nodeId, null, "the flow calls `${stop.port}` here, but the recorded run had returned"))
                } else {
                    result(Status.Stopped, stoppedAt = stop.nodeId)
                }
            } catch (diverged: Diverged) {
                result(Status.Diverged, divergence = diverged.divergence)
            }
        }

        /** Gives [wait] the journal's next call: the first waiting port it is a call to. */
        fun answer(wait: Wait) {
            val first = wait.ports.first()
            if (next >= journal.calls.size) throw Stop(first.node.id, first.port)
            val index = next
            val recorded = journal.calls[index]
            val port = wait.ports.firstOrNull { it.port == recorded.port }
                ?: if (wait.ports.size == 1) {
                    diverge(first.node.id, "the flow calls `${first.port}` here, the recording has `${recorded.port}`", index)
                } else {
                    diverge(first.node.id, "the flow waits at ${wait.ports.joinToString { "`${it.port}`" }} here, the recording has `${recorded.port}`", index)
                }
            val expected = port.input.text
            if (expected != null && expected != recorded.input.text) {
                diverge(port.node.id, "`${port.port}` gets $expected here, the recording has ${recorded.input.text}", index)
            }
            next++
            calls += CallSite(index, port.node.id, port.port, port.port in tFunctions, recorded.input, recorded.output)
            wait.answered = port
            wait.index = index
        }

        fun result(status: Status, divergence: Divergence? = null, stoppedAt: String? = null) =
            RunTrace(journal.definition, status, calls.toList(), visits.toMap(), divergence, stoppedAt)

        fun diverge(nodeId: String?, reason: String, callIndex: Int? = null): Nothing =
            throw Diverged(Divergence(nodeId, callIndex, reason))

        suspend fun SequenceScope<Wait>.walk(id: String, input: V, env: Map<String, V>): V {
            val node = nodes[id] ?: diverge(id, "no node $id in the flow")
            visits[id] = (visits[id] ?: 0) + 1
            return when (node.kind) {
                "Action" -> call(node, input)
                "Passing" -> {
                    val names = node.attrs["names"]?.split(",")
                    var scope = env
                    var value = input
                    node.children.forEachIndexed { i, child ->
                        value = walk(child, value, scope)
                        scope = scope + ((names?.getOrNull(i) ?: "step${i + 1}") to value)
                    }
                    value
                }

                "Tuple" -> V.Pair(walk(node.children[0], input, env), walk(node.children[1], input, env))
                "Ref" -> {
                    val name = node.attrs["name"] ?: node.label
                    env[name] ?: diverge(id, "`$name` isn't bound here")
                }

                "Branch" -> {
                    // A recorded value, or one the flow built itself (`OneOf.First(openArticle(p))` out of a race).
                    val isA: (String) -> Boolean = when (input) {
                        is V.Recorded -> input.value::isA
                        is V.Constructed -> { case -> case == input.fqName }
                        else -> diverge(id, "can't tell which arm runs: the value it switches on (${input.text ?: "unknown"}) wasn't recorded")
                    }
                    val arm = node.children.indices.firstOrNull { i -> node.attrs["case$i"]?.let(isA) == true }
                        ?: diverge(id, "the ${input.text ?: (input as? V.Constructed)?.fqName} it switches on is none of the cases: the flow would reach `else -> TODO`")
                    walk(node.children[arm], input, env + ((node.attrs["binds"] ?: "branch") to input))
                }

                "StateLoop" -> loop(node, input, env)
                "EndlessLoop" -> endless(node, input, env)
                "ScopeCall" -> if (node.attrs["returns"] == "Nothing") forever(node, input, env) else walk(node.children.single(), input, env)
                "Race" -> race(node, input, env)
                // The journal holds values as text, not objects: a property of one isn't known. A case the
                // flow built from one value (`OneOf.First(x)`) has that value as its one property.
                "Project" -> (input as? V.Constructed)?.inner ?: V.Unknown
                // A constant prints as the recorder writes it: `kotlin.Unit`, `42`, `text`.
                "Literal" -> V.Const((node.attrs["text"] ?: node.label).removeSurrounding("\"").removeSuffix("L"))
                // The source, then each field, for the ports they call; the copy itself has no text.
                "Copy" -> node.children.forEach { walk(it, input, env) }.let { V.Unknown }
                "Construct" -> V.Constructed(
                    node.attrs["fqName"] ?: node.label,
                    if (node.children.isEmpty()) input else node.children.map { walk(it, input, env) }.let { V.Unknown },
                )
                "Todo" -> diverge(id, "the run reaches an empty arm (TODO)")
                else -> diverge(id, "can't walk a ${node.kind} node")
            }
        }

        /** A state loop: round again on its `again` case, return the `exit` case's value. */
        suspend fun SequenceScope<Wait>.loop(node: FlowGraph.Node, input: V, env: Map<String, V>): V {
            val again = node.attrs["again"]
            val exit = node.attrs["exit"]
            var state = input
            var empty = 0
            while (true) {
                val before = next
                val step = walk(node.children.single(), state, env + ((node.attrs["binds"] ?: "state") to state))
                val built = step as? V.Constructed ?: diverge(node.id, "the step didn't end with ${again ?: "again"} or ${exit ?: "exit"}")
                when (built.fqName) {
                    again -> state = built.inner
                    exit -> return built.inner
                    else -> diverge(node.id, "the step built ${built.fqName}, neither again nor exit")
                }
                if (next == before && ++empty > MAX_EMPTY_ITERATIONS) diverge(node.id, "the loop goes round without calling any port")
            }
        }

        /** A loop that never returns (`updateLoop`): each step's result is the next state. */
        suspend fun SequenceScope<Wait>.endless(node: FlowGraph.Node, input: V, env: Map<String, V>): V {
            var state = input
            var empty = 0
            while (true) {
                val before = next
                state = walk(node.children.single(), state, env + ((node.attrs["binds"] ?: "state") to state))
                if (next == before && ++empty > MAX_EMPTY_ITERATIONS) diverge(node.id, "the loop goes round without calling any port")
            }
        }

        /** A scope that never returns (`whileActive`): runs its body until the recording stops it. */
        suspend fun SequenceScope<Wait>.forever(node: FlowGraph.Node, input: V, env: Map<String, V>): V {
            var empty = 0
            while (true) {
                val before = next
                walk(node.children.single(), input, env)
                if (next == before && ++empty > MAX_EMPTY_ITERATIONS) diverge(node.id, "the loop goes round without calling any port")
            }
        }

        /**
         * A race (`parallel`): every branch runs on the same input, side by side, until one returns;
         * its value is the race's. Each branch walks as its own coroutine; the race waits for any of
         * their ports at once and resumes the branch whose port the journal calls next.
         */
        suspend fun SequenceScope<Wait>.race(node: FlowGraph.Node, input: V, env: Map<String, V>): V {
            val names = node.attrs["binds"]?.split(",")
            class Branch(val walk: Iterator<Wait>, val result: Array<V?>) {
                var waiting: Wait? = null
            }

            /** Runs [branch] to its next wait; its value when it returns instead. */
            fun advance(branch: Branch): V? {
                if (branch.walk.hasNext()) {
                    branch.waiting = branch.walk.next()
                    return null
                }
                branch.waiting = null
                return branch.result[0]
            }

            val branches = node.children.mapIndexed { i, child ->
                val result = arrayOfNulls<V>(1)
                val bound = env + ((names?.getOrNull(i) ?: "it") to input)
                Branch(sequence { result[0] = walk(child, input, bound) }.iterator(), result)
            }
            /** Waits for any of [ports]' branches and resumes the one the journal calls; its value if it returns. */
            suspend fun SequenceScope<Wait>.step(ports: List<Port>): V? {
                val wait = Wait(ports, parkedAt = branches.firstNotNullOfOrNull { it.waiting?.parkedAt })
                yield(wait)
                val answered = wait.answered ?: return null
                val branch = branches.first { answered in it.waiting?.ports.orEmpty() }
                val inner = branch.waiting!!
                inner.answered = answered
                inner.index = wait.index
                return advance(branch)
            }

            /**
             * The winner's [value], once the calls the losers started before it won are placed: they
             * come later in the journal (calls are logged as they start) and have no result (cancelled).
             */
            suspend fun SequenceScope<Wait>.won(value: V): V {
                while (true) {
                    val peek = journal.calls.getOrNull(next) ?: return value
                    if (peek.output != null) return value
                    val losers = branches.flatMap { it.waiting?.ports.orEmpty() }.filter { it.port == peek.port }
                    if (losers.isEmpty()) return value
                    step(losers)
                }
            }

            branches.forEach { branch -> advance(branch)?.let { return won(it) } }
            while (true) {
                step(branches.flatMap { it.waiting?.ports.orEmpty() })?.let { return won(it) }
            }
        }

        /** A port call: waits for the journal's call to it; a call without a result parks here for good. */
        suspend fun SequenceScope<Wait>.call(node: FlowGraph.Node, input: V): V {
            val port = Port(node, node.attrs["port"] ?: node.label, input)
            val wait = Wait(listOf(port))
            yield(wait)
            val output = journal.calls[wait.index].output
            if (output == null) {
                while (true) yield(Wait(emptyList(), parkedAt = port))
            }
            return V.Recorded(output)
        }
    }

    /** A value during the walk: recorded, built from recorded ones, or not known. */
    private sealed interface V {
        /** Its `toString()`, when the walk knows it. */
        val text: String?

        data class Recorded(val value: Journal.Value) : V {
            override val text get() = value.text
        }

        /** `a.to(b)`: prints like Kotlin's `Pair`. */
        data class Pair(val first: V, val second: V) : V {
            override val text get() = first.text?.let { a -> second.text?.let { b -> "($a, $b)" } }
        }

        data class Const(override val text: String) : V

        data class Constructed(val fqName: String, val inner: V) : V {
            override val text: String? get() = null
        }

        data object Unknown : V {
            override val text: String? get() = null
        }
    }

    private class Stop(val nodeId: String, val port: String) : RuntimeException(null, null, false, false)

    private class Diverged(val divergence: Divergence) : RuntimeException(divergence.reason, null, false, false)
}
