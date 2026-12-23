package com.genovich.visualide.graph

/**
 * Writes a [FlowGraph] as JSON (`docs/graph-json.md`). By hand, because the engine depends on
 * nothing but the stdlib; the shape is small and fixed.
 */
object GraphJson {

    fun write(graph: FlowGraph, pretty: Boolean = true): String =
        Writer(pretty).apply { value(graph.toJson()) }.toString()

    private fun FlowGraph.toJson(): Map<String, Any?> = linkedMapOf(
        "format" to FlowGraph.FORMAT,
        "version" to FlowGraph.VERSION,
        "definitions" to definitions.map { it.toJson() },
        "palette" to palette?.let { linkedMapOf("scopes" to it.scopes, "loops" to it.loops, "endlessLoops" to it.endlessLoops, "races" to it.races) },
    ) + (if (wiring.isEmpty()) emptyMap() else mapOf("wiring" to wiring.map { it.toJson() }))

    private fun FlowGraph.WiredFlow.toJson(): Map<String, Any?> = linkedMapOf(
        "definition" to definition,
        "file" to file,
        "line" to line,
        "ports" to ports,
    ) + (if (via.isEmpty()) emptyMap() else mapOf("via" to via))

    private fun FlowGraph.Definition.toJson(): Map<String, Any?> = linkedMapOf(
        "name" to name,
        "file" to file,
        "drifted" to drifted,
        "error" to error,
    ) + (if (leaf) mapOf("leaf" to true) else emptyMap()) + linkedMapOf(
        "typeParameters" to typeParameters,
        "inputType" to inputType,
        "outputType" to outputType,
        "ports" to ports.map {
            linkedMapOf(
                "name" to it.name,
                "inputType" to it.inputType,
                "outputType" to it.outputType,
                "tFunction" to it.tFunction,
                "default" to it.default,
            )
        },
        "root" to root,
        "nodes" to nodes.map {
            linkedMapOf(
                "id" to it.id,
                "kind" to it.kind,
                "label" to it.label,
                "parent" to it.parent,
                "slot" to it.slot,
                "children" to it.children,
                "attrs" to it.attrs,
            )
        },
        "edges" to edges.map {
            linkedMapOf("from" to it.from, "to" to it.to, "kind" to it.kind, "label" to it.label)
        },
        "code" to code,
    ).apply {
        diff?.let { put("diff", it.toJson()) } // only on a flow_diff graph
        run?.let { put("run", it.toJson()) } // only on a trace_run graph
    }

    private fun com.genovich.visualide.run.RunTrace.toJson(): Map<String, Any?> = linkedMapOf(
        "definition" to definition,
        "status" to status.name.lowercase(),
        "stoppedAt" to stoppedAt,
        "divergence" to divergence?.let { linkedMapOf("node" to it.nodeId, "call" to it.callIndex, "reason" to it.reason) },
        "visits" to visits,
        "calls" to calls.map {
            linkedMapOf(
                "index" to it.index,
                "node" to it.nodeId,
                "port" to it.port,
                "tFunction" to it.tFunction,
                "input" to it.input.text,
                "output" to it.output?.text,
            )
        },
    )

    private fun FlowDiff.DefinitionDiff.toJson(): Map<String, Any?> = linkedMapOf(
        "status" to status.name.lowercase(),
        "signature" to signature?.let { listOf(it.first, it.second) },
        "ports" to ports.map {
            linkedMapOf(
                "name" to it.name,
                "status" to it.status.name.lowercase(),
                "before" to it.before?.let { p -> "${p.inputType} → ${p.outputType}" + if (p.tFunction) " [T-function]" else "" },
                "after" to it.after?.let { p -> "${p.inputType} → ${p.outputType}" + if (p.tFunction) " [T-function]" else "" },
            )
        },
        "nodes" to nodes.map {
            linkedMapOf(
                "status" to it.status.name.lowercase(),
                "id" to it.id,
                "oldId" to it.oldId,
                "kind" to it.kind,
                "label" to it.label,
                "parent" to it.parent,
                "details" to it.details,
            )
        },
    )

    private class Writer(private val pretty: Boolean) {
        private val out = StringBuilder()
        private var depth = 0

        override fun toString() = out.toString()

        fun value(v: Any?) {
            when (v) {
                null -> out.append("null")
                is Boolean, is Int -> out.append(v.toString())
                is String -> string(v)
                is Map<*, *> -> container('{', '}', v.entries.toList()) { (k, value) ->
                    string(k.toString()); out.append(if (pretty) ": " else ":"); value(value)
                }
                is List<*> -> container('[', ']', v) { value(it) }
                else -> error("not JSON: ${v::class}")
            }
        }

        private fun <T> container(open: Char, close: Char, items: List<T>, item: (T) -> Unit) {
            out.append(open)
            if (items.isEmpty()) {
                out.append(close); return
            }
            // Short scalar lists stay on one line: they read better and diff the same.
            val inline = !pretty || items.all { it == null || it is String || it is Boolean || it is Int } && items.size <= 8
            depth++
            items.forEachIndexed { i, it ->
                if (i > 0) out.append(',')
                if (!inline) newline() else if (i > 0 && pretty) out.append(' ')
                item(it)
            }
            depth--
            if (!inline) newline()
            out.append(close)
        }

        private fun newline() {
            out.append('\n')
            repeat(depth) { out.append("  ") }
        }

        private fun string(s: String) {
            out.append('"')
            for (c in s) when {
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                // `<` too, so the JSON can sit inside an HTML <script> without closing it.
                c == '<' -> out.append("\\u003c")
                c < ' ' -> out.append("\\u%04x".format(c.code))
                else -> out.append(c)
            }
            out.append('"')
        }
    }
}
