package com.genovich.visualide.graph

/**
 * What changed in the flow between two graphs of the same project (M4's `flow_diff`): the review
 * question "what does this change do to the logic", answered on the diagram instead of the text.
 *
 * Definitions match by name, ports by name. Inside a body the trees are compared top-down: a
 * sequence's steps match by content (longest common subsequence of whole subtrees), so inserting
 * a step reports one added step rather than every later step as changed; other children match by
 * their slot (`case specimen.TooLow`, `first`, `body`). Two unmatched children of the same kind in
 * the same gap are taken as one changed node and compared further down.
 *
 * Node ids are structural, so the same node can have a different id before and after; a change
 * names the node by its id in the new graph and, for a removed node, by its id in the old one.
 */
data class FlowDiff(val definitions: List<DefinitionDiff>) {

    val changed: Boolean get() = definitions.any { it.status != Status.UNCHANGED }

    enum class Status { ADDED, REMOVED, CHANGED, UNCHANGED }

    data class DefinitionDiff(
        val name: String,
        val status: Status,
        /** `input → output` before and after, when it changed. */
        val signature: Pair<String, String>? = null,
        val ports: List<PortChange> = emptyList(),
        val nodes: List<NodeChange> = emptyList(),
    )

    data class PortChange(val name: String, val status: Status, val before: FlowGraph.Port?, val after: FlowGraph.Port?)

    data class NodeChange(
        val status: Status,
        /** The node in the new graph (added, changed). */
        val id: String?,
        /** The node in the old graph (removed, changed). */
        val oldId: String?,
        val kind: String,
        val label: String,
        /** For a removed node: the new id of the parent it was removed from. */
        val parent: String? = null,
        /** For a changed node: what differs, one line each (`label`, `type`, `attrs`). */
        val details: List<String> = emptyList(),
    )

    /**
     * [after] with this diff on it, for a renderer: every added or changed node gets a `diff` attr
     * (`added`/`changed`), every definition its [DefinitionDiff] (removed nodes and ports are only
     * there, since they have no box), and a definition that no longer exists is left out.
     */
    fun annotate(after: FlowGraph): FlowGraph {
        val byName = definitions.associateBy { it.name }
        return after.copy(definitions = after.definitions.map { definition ->
            val diff = byName[definition.name] ?: return@map definition
            val marks = diff.nodes.filter { it.id != null }.associate { it.id!! to it.status.name.lowercase() }
            definition.copy(
                diff = diff,
                nodes = definition.nodes.map { node ->
                    marks[node.id]?.let { node.copy(attrs = node.attrs + ("diff" to it)) } ?: node
                },
            )
        })
    }

    /** The diff as text for the agent and the user: one block per definition that changed. */
    fun format(base: String): String = buildString {
        val changed = definitions.filter { it.status != Status.UNCHANGED }
        if (changed.isEmpty()) {
            append("No change to the flow since $base.")
            return@buildString
        }
        append("Flow changes since $base:")
        changed.forEach { definition ->
            append("\n\n").append(definition.name).append(": ").append(definition.status.name.lowercase())
            definition.signature?.let { (was, now) -> append("\n  signature: $was  ⇒  $now") }
            definition.ports.forEach { port ->
                val shown = port.after ?: port.before!!
                val tag = if (shown.tFunction) "  [T-function]" else ""
                append("\n  port ${port.status.name.lowercase()}: ${port.name}")
                when (port.status) {
                    Status.CHANGED -> append(": ${port.before!!.describe()}  ⇒  ${port.after!!.describe()}")
                    else -> append(" (${shown.inputType} → ${shown.outputType})$tag")
                }
            }
            definition.nodes.forEach { node ->
                append("\n  ${node.status.name.lowercase()} ")
                append(if (node.status == Status.REMOVED) "(was ${node.oldId})" else node.id)
                append(": ${node.kind} ${node.label}")
                node.details.forEach { append("\n      ").append(it) }
            }
        }
    }

    private fun FlowGraph.Port.describe() =
        "$inputType → $outputType" + if (tFunction) " [T-function]" else ""

    companion object {
        fun of(before: FlowGraph, after: FlowGraph): FlowDiff {
            val old = before.definitions.associateBy { it.name }
            val new = after.definitions.associateBy { it.name }
            val names = (after.definitions.map { it.name } + before.definitions.map { it.name }).distinct()
            return FlowDiff(names.map { name -> diffOf(name, old[name], new[name]) })
        }

        private fun diffOf(name: String, before: FlowGraph.Definition?, after: FlowGraph.Definition?): DefinitionDiff {
            if (before == null) return DefinitionDiff(name, Status.ADDED)
            if (after == null) return DefinitionDiff(name, Status.REMOVED)

            val signature = ("${before.inputType} → ${before.outputType}" to "${after.inputType} → ${after.outputType}")
                .takeIf { it.first != it.second }

            val oldPorts = before.ports.associateBy { it.name }
            val newPorts = after.ports.associateBy { it.name }
            val ports = (after.ports.map { it.name } + before.ports.map { it.name }).distinct().mapNotNull { port ->
                val was = oldPorts[port]
                val now = newPorts[port]
                when {
                    was == null -> PortChange(port, Status.ADDED, null, now)
                    now == null -> PortChange(port, Status.REMOVED, was, null)
                    was != now -> PortChange(port, Status.CHANGED, was, now)
                    else -> null
                }
            }

            val nodes = TreeDiff(before, after).run()
            val status = if (signature == null && ports.isEmpty() && nodes.isEmpty() && before.error == after.error) {
                Status.UNCHANGED
            } else {
                Status.CHANGED
            }
            return DefinitionDiff(name, status, signature, ports, nodes)
        }

        /** Attributes that point at other nodes by id, which shift with the tree and say nothing on their own. */
        private val POSITIONAL_ATTRS = setOf("source", "loop", "inputType", "outputType")
    }

    private class TreeDiff(val before: FlowGraph.Definition, val after: FlowGraph.Definition) {
        val old = before.nodes.associateBy { it.id }
        val new = after.nodes.associateBy { it.id }
        val changes = mutableListOf<NodeChange>()
        val hashes = HashMap<Pair<Boolean, String>, String>()

        fun run(): List<NodeChange> {
            val oldRoot = before.root?.let(old::get)
            val newRoot = after.root?.let(new::get)
            when {
                oldRoot == null && newRoot == null -> Unit
                oldRoot == null -> added(newRoot!!)
                newRoot == null -> removed(oldRoot, parent = null)
                else -> match(oldRoot, newRoot)
            }
            return changes
        }

        /** The node itself, without its children or what its ids point at. */
        private fun local(node: FlowGraph.Node) =
            "${node.kind}|${node.label}|" + node.attrs.filterKeys { it !in POSITIONAL_ATTRS }.toSortedMap()

        // A Ref ignores its input (it reads a name), so only what it yields counts.
        private fun types(node: FlowGraph.Node) =
            if (node.kind == "Ref") "${node.attrs["outputType"]}" else "${node.attrs["inputType"]} → ${node.attrs["outputType"]}"

        /** The whole subtree's content, types included: equal hashes mean nothing changed below. */
        private fun hash(node: FlowGraph.Node, isNew: Boolean): String = hashes.getOrPut(isNew to node.id) {
            val nodes = if (isNew) new else old
            local(node) + "|" + types(node) + "[" + node.children.mapNotNull(nodes::get).joinToString(",") { hash(it, isNew) } + "]"
        }

        private fun match(was: FlowGraph.Node, now: FlowGraph.Node) {
            if (hash(was, false) == hash(now, true)) return
            val details = buildList {
                if (was.label != now.label) add("label: ${was.label} → ${now.label}")
                if (types(was) != types(now)) add("type: ${types(was)}  ⇒  ${types(now)}")
                val wasAttrs = was.attrs.filterKeys { it !in POSITIONAL_ATTRS && it != "port" }
                val nowAttrs = now.attrs.filterKeys { it !in POSITIONAL_ATTRS && it != "port" }
                (wasAttrs.keys + nowAttrs.keys).forEach { key ->
                    if (wasAttrs[key] != nowAttrs[key]) add("$key: ${wasAttrs[key]} → ${nowAttrs[key]}")
                }
            }
            if (details.isNotEmpty()) changes += NodeChange(Status.CHANGED, now.id, was.id, now.kind, now.label, details = details)
            matchChildren(was, now)
        }

        private fun matchChildren(was: FlowGraph.Node, now: FlowGraph.Node) {
            val a = was.children.mapNotNull(old::get)
            val b = now.children.mapNotNull(new::get)
            val bySlot = a.all { !it.slot.isStep() } && b.all { !it.slot.isStep() } &&
                a.map { it.slot }.distinct().size == a.size && b.map { it.slot }.distinct().size == b.size
            if (bySlot) {
                val oldBySlot = a.associateBy { it.slot }
                val newSlots = b.mapTo(HashSet()) { it.slot }
                b.forEach { child -> oldBySlot[child.slot]?.let { match(it, child) } ?: added(child) }
                a.filter { it.slot !in newSlots }.forEach { removed(it, parent = now.id) }
                return
            }
            // A sequence: keep the longest run of unchanged steps, then pair up what's left per gap.
            val pairs = lcs(a.map { hash(it, false) }, b.map { hash(it, true) })
            var i = 0
            var j = 0
            for ((pi, pj) in pairs + (a.size to b.size)) {
                gap(a.subList(i, pi), b.subList(j, pj), now.id)
                i = pi + 1
                j = pj + 1
            }
        }

        private fun gap(removedSide: List<FlowGraph.Node>, addedSide: List<FlowGraph.Node>, parent: String) {
            val left = removedSide.toMutableList()
            addedSide.forEach { child ->
                val same = left.firstOrNull { it.kind == child.kind }
                if (same != null) {
                    left.remove(same)
                    match(same, child)
                } else {
                    added(child)
                }
            }
            left.forEach { removed(it, parent) }
        }

        private fun added(node: FlowGraph.Node) {
            changes += NodeChange(Status.ADDED, node.id, null, node.kind, node.label)
        }

        private fun removed(node: FlowGraph.Node, parent: String?) {
            changes += NodeChange(Status.REMOVED, null, node.id, node.kind, node.label, parent = parent)
        }

        private fun String?.isStep() = this != null && startsWith("step ")

        /** Index pairs of a longest common subsequence of [a] and [b]. */
        private fun lcs(a: List<String>, b: List<String>): List<Pair<Int, Int>> {
            val len = Array(a.size + 1) { IntArray(b.size + 1) }
            for (x in a.indices.reversed()) for (y in b.indices.reversed()) {
                len[x][y] = if (a[x] == b[y]) len[x + 1][y + 1] + 1 else maxOf(len[x + 1][y], len[x][y + 1])
            }
            val out = mutableListOf<Pair<Int, Int>>()
            var x = 0
            var y = 0
            while (x < a.size && y < b.size) {
                when {
                    a[x] == b[y] -> { out += x to y; x++; y++ }
                    len[x + 1][y] >= len[x][y + 1] -> x++
                    else -> y++
                }
            }
            return out
        }
    }
}
