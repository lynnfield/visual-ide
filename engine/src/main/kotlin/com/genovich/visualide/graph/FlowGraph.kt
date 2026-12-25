package com.genovich.visualide.graph

import com.genovich.visualide.actions.Action
import com.genovich.visualide.actions.ActionDefinition
import com.genovich.visualide.actions.ActionLayout
import com.genovich.visualide.actions.Branch
import com.genovich.visualide.actions.Construct
import com.genovich.visualide.actions.Copy
import com.genovich.visualide.actions.Literal
import com.genovich.visualide.actions.EndlessLoop
import com.genovich.visualide.actions.NodePalette
import com.genovich.visualide.actions.Passing
import com.genovich.visualide.actions.Project
import com.genovich.visualide.actions.Race
import com.genovich.visualide.actions.Ref
import com.genovich.visualide.actions.ScopeCall
import com.genovich.visualide.actions.Show
import com.genovich.visualide.actions.StateLoop
import com.genovich.visualide.actions.Tuple
import java.util.IdentityHashMap

/**
 * The engine's graph JSON (`docs/graph-json.md`): what a viewer outside any IDE gets — the
 * standalone HTML viewer (`viewer/`), M4's `show_flow` MCP App, later a WebXR scene.
 *
 * A compound graph, not a picture: a flat list of nodes (each with its `parent` and ordered
 * `children`) plus typed edges, and no coordinates. Every renderer lays it out its own way (2D
 * nested boxes today, 3D later), so nothing here is tied to a screen.
 *
 * Node ids are structural paths from the body's root (`"0"`, `"0.0.3"`, …): the same code always
 * gives the same ids, so a viewer keeps its selection across reloads and a later edit protocol can
 * address a node by id ("replace 0.0.3") without the engine storing anything.
 */
data class FlowGraph(
    val definitions: List<Definition>,
    val palette: Palette? = null,
    /** Which flow each port runs where the app wires it; empty when no wiring could be read. */
    val wiring: List<WiredFlow> = emptyList(),
) {
    /**
     * One flow as the app builds it (`ManageItems(createItem = CreateItem(…))`): the same definition
     * wired in two places is two of these. [ports] holds only the ports known to run another flow,
     * each by its index in [FlowGraph.wiring]; nothing points back to a flow that contains it.
     */
    data class WiredFlow(
        val definition: String,
        val file: String,
        val line: Int,
        val ports: Map<String, Int>,
        /** For a port that gets its flow inside something else (a decorator, an adapter): that thing's name. */
        val via: Map<String, String> = emptyMap(),
    )

    data class Definition(
        val name: String,
        val file: String?,
        val drifted: Boolean,
        /** Why the body didn't parse, when it didn't (the body is then empty). */
        val error: String?,
        val typeParameters: List<String>,
        val inputType: String,
        val outputType: String,
        val ports: List<Port>,
        /** The body's root node id, or null for an empty body. */
        val root: String?,
        val nodes: List<Node>,
        val edges: List<Edge>,
        /** The generated Kotlin: `function`, `assembly`, and `uiStateFlow` when there are T-functions. */
        val code: Map<String, String>,
        /** Set by [FlowDiff.annotate]: what changed against a base revision (`flow_diff`). */
        val diff: FlowDiff.DefinitionDiff? = null,
        /** Set by `trace_run`: a recorded run placed on this flow (M5, `docs/record-replay.md`). */
        val run: com.genovich.visualide.run.RunTrace? = null,
        /** A leaf: no `Action` ports, a port's plain-Kotlin implementation with no flow to draw ([error] says so). */
        val leaf: Boolean = false,
    )

    data class Port(
        val name: String,
        val inputType: String,
        val outputType: String,
        /** A T-function: the boundary where the logic hands control to the outside world. */
        val tFunction: Boolean,
        /** Its assembly-plane default (`"Show"`), or null when the port is required. */
        val default: String?,
    )

    data class Node(
        val id: String,
        /** `Action`, `Passing`, `Tuple`, `Ref`, `Branch`, `ScopeCall`, `StateLoop`, `EndlessLoop`, `Race`, `Construct`, `Copy`, `Project`, `Literal`, or `Todo`. */
        val kind: String,
        val label: String,
        val parent: String?,
        /** The role this node plays in its parent: `step 2`, `case specimen.TooLow`, `first`, `body`… */
        val slot: String?,
        val children: List<String>,
        /** Kind-specific facts, all strings: `port`, `tFunction`, `fqName`, `name` and `source` (a Ref's binder), `binds` (the name a node binds), `role`… */
        val attrs: Map<String, String>,
    )

    data class Edge(
        val from: String,
        val to: String,
        /** `flow`: a step's result feeds the next step. `value`: a [Ref] reads what `from` bound. */
        val kind: String,
        val label: String? = null,
    )

    data class Palette(
        val scopes: List<String>,
        val loops: List<String>,
        val endlessLoops: List<String> = emptyList(),
        val races: List<String> = emptyList(),
    )

    companion object {
        const val FORMAT = "visual-ide.graph"
        const val VERSION = 1

        fun of(palette: NodePalette? = null, vararg definitions: Pair<ActionDefinition, String?>): FlowGraph =
            FlowGraph(
                definitions = definitions.map { (definition, file) -> definitionOf(definition, file) },
                palette = palette?.let { paletteOf(it) },
            )

        fun paletteOf(palette: NodePalette) = Palette(
            scopes = palette.scopeKinds.map { it.fqName },
            loops = palette.loopKinds.map { it.fqName },
            endlessLoops = palette.endlessLoopKinds.map { it.fqName },
            races = palette.raceKinds.map { it.fqName },
        )

        fun definitionOf(definition: ActionDefinition, file: String? = null, error: String? = null): Definition {
            // Each node's input → output, as inference passes it; keyed by identity, since equal
            // nodes (two `showResult(branch)` arms) are still different boxes.
            val types = IdentityHashMap<ActionLayout, Pair<String, String>>()
            val signature = definition.signature { layout, input, output -> types[layout] = input to output }
            val ports = signature.ports.map { (name, io) ->
                val default = definition.portDefaults[name]
                Port(name, io.first, io.second, tFunction = default == Show, default = default?.let { "Show" })
            }
            val tFunctions = ports.filter { it.tFunction }.mapTo(mutableSetOf()) { it.name }
            val builder = Builder(tFunctions, types, definition.declaredTypes?.ports.orEmpty())
            val root = definition.body?.let {
                builder.visit(it, id = "0", parent = null, slot = "body", scope = Scope(mapOf(ActionDefinition.INPUT_PARAM_NAME to DEFINITION_INPUT)))
            }
            return Definition(
                name = definition.name,
                file = file,
                drifted = definition.isDrifted,
                error = error,
                typeParameters = signature.typeParameters,
                inputType = signature.inputType,
                outputType = signature.outputType,
                ports = ports,
                root = root,
                nodes = builder.nodes,
                edges = builder.edges,
                code = buildMap {
                    put("function", definition.generate())
                    put("assembly", definition.generateAssembly())
                    definition.generateUiStateFlow()?.let { put("uiStateFlow", it) }
                },
            ).withConstructRoles()
        }

        /** A [Ref] to the definition's own `input` points here: the viewer draws it as the entry. */
        const val DEFINITION_INPUT = "input"
    }

    /** The names in scope at a node, each mapped to the id of the node that binds it. */
    private class Scope(val names: Map<String, String>) {
        fun with(name: String, id: String) = Scope(names + (name to id))
    }

    private class Builder(
        val tFunctions: Set<String>,
        val types: Map<ActionLayout, Pair<String, String>>,
        val declaredPorts: Map<String, Pair<String, String>>,
    ) {
        val nodes = mutableListOf<Node>()
        val edges = mutableListOf<Edge>()

        fun visit(layout: ActionLayout, id: String, parent: String?, slot: String?, scope: Scope): String {
            val children = mutableListOf<String>()
            val attrs = linkedMapOf<String, String>()
            // Reserve this node's place so the list reads in pre-order.
            val index = nodes.size
            nodes.add(Node(id, "", "", parent, slot, emptyList(), emptyMap()))

            fun child(child: ActionLayout?, n: Int, slot: String, scope: Scope): String? =
                child?.let { visit(it, "$id.$n", id, slot, scope).also(children::add) }

            val (kind, label) = when (layout) {
                is Action -> {
                    attrs["port"] = layout.name
                    attrs["tFunction"] = (layout.name in tFunctions).toString()
                    "Action" to layout.name
                }

                is Passing -> {
                    var stepScope = scope
                    var previous: String? = null
                    layout.body.forEachIndexed { i, step ->
                        val stepName = layout.nameOf(i)
                        val stepId = child(step, i, "step ${i + 1}", stepScope)!!
                        previous?.let { edges.add(Edge(it, stepId, "flow")) }
                        previous = stepId
                        stepScope = stepScope.with(stepName, stepId)
                    }
                    if (layout.bindings.isNotEmpty()) attrs["names"] = layout.body.indices.joinToString(",") { layout.nameOf(it) }
                    "Passing" to "sequence"
                }

                is Tuple -> {
                    child(layout.first, 0, "first", scope)
                    child(layout.second, 1, "second", scope)
                    "Tuple" to "pair"
                }

                is Ref -> {
                    attrs["name"] = layout.name
                    scope.names[layout.name]?.let {
                        attrs["source"] = it
                        edges.add(Edge(it, id, "value", layout.name))
                    }
                    "Ref" to layout.name
                }

                is Branch -> {
                    val subject = id
                    layout.cases.forEachIndexed { i, case ->
                        val caseScope = scope.with(layout.subjectName, subject)
                        attrs["case$i"] = case.caseTypeQualifiedName
                        if (case.body == null) {
                            // An empty arm is still an arm: show it as a TODO slot.
                            val todoId = "$id.$i"
                            nodes.add(Node(todoId, "Todo", "TODO", id, "case ${case.caseTypeQualifiedName}", emptyList(), emptyMap()))
                            children.add(todoId)
                        } else {
                            child(case.body, i, "case ${case.caseTypeQualifiedName}", caseScope)
                        }
                    }
                    attrs["binds"] = layout.subjectName
                    "Branch" to "when"
                }

                is ScopeCall -> {
                    attrs["fqName"] = layout.kind.fqName
                    attrs["returns"] = layout.kind.returns.name
                    child(layout.body, 0, "body", scope)
                    "ScopeCall" to layout.kind.label
                }

                is StateLoop -> {
                    attrs["fqName"] = layout.kind.fqName
                    attrs["again"] = layout.kind.again.fqName
                    attrs["exit"] = layout.kind.exit.fqName
                    attrs["binds"] = layout.stateName
                    child(layout.body, 0, "step", scope.with(layout.stateName, id))
                    "StateLoop" to layout.kind.label
                }

                is EndlessLoop -> {
                    attrs["fqName"] = layout.kind.fqName
                    attrs["binds"] = layout.stateName
                    child(layout.body, 0, "step", scope.with(layout.stateName, id))
                    "EndlessLoop" to layout.kind.label
                }

                is Race -> {
                    attrs["fqName"] = layout.kind.fqName
                    if (layout.parameterNames.isNotEmpty()) attrs["binds"] = layout.branches.indices.joinToString(",") { layout.parameterName(it) }
                    layout.branches.forEachIndexed { i, branch ->
                        if (branch == null) {
                            val todoId = "$id.$i"
                            nodes.add(Node(todoId, "Todo", "TODO", id, "branch ${i + 1}", emptyList(), emptyMap()))
                            children.add(todoId)
                        } else {
                            child(branch, i, "branch ${i + 1}", scope.with(layout.parameterName(i), id))
                        }
                    }
                    "Race" to layout.kind.label
                }

                is Literal -> {
                    attrs["text"] = layout.text
                    "Literal" to (if (layout.text == Literal.UNIT) "Unit" else layout.text)
                }

                is Project -> {
                    attrs["property"] = layout.property
                    "Project" to ".${layout.property}"
                }

                is Copy -> {
                    child(layout.source, 0, "source", scope)
                    layout.fields.forEachIndexed { i, field -> child(field.value, i + 1, field.name, scope) }
                    val names = layout.fields.joinToString { it.name }
                    attrs["fields"] = names
                    "Copy" to "copy $names"
                }

                is Construct -> {
                    attrs["fqName"] = layout.kind.fqName
                    layout.arguments.forEachIndexed { i, argument -> child(argument, i, "argument ${i + 1}", scope) }
                    "Construct" to layout.kind.label
                }

                else -> layout::class.simpleName.orEmpty() to (layout::class.simpleName.orEmpty())
            }
            types[layout]?.let { (input, output) ->
                // A port says itself what it takes. The value flowing in may only have a type variable (a property read, [Project]).
                attrs["inputType"] = (layout as? Action)?.let { declaredPorts[it.name]?.first } ?: input
                attrs["outputType"] = output
            }
            nodes[index] = Node(id, kind, label, parent, slot, children, attrs)
            return id
        }
    }
}

/** Marks a [Construct] as its enclosing loop's `again` or `exit` case, once the loop is known. */
private fun FlowGraph.Definition.withConstructRoles(): FlowGraph.Definition {
    val byId = nodes.associateBy { it.id }
    fun loopOf(node: FlowGraph.Node): FlowGraph.Node? {
        var current = node.parent?.let(byId::get)
        while (current != null && current.kind != "StateLoop") current = current.parent?.let(byId::get)
        return current
    }
    return copy(nodes = nodes.map { node ->
        if (node.kind != "Construct") return@map node
        val loop = loopOf(node) ?: return@map node
        val role = when (node.attrs["fqName"]) {
            loop.attrs["again"] -> "again"
            loop.attrs["exit"] -> "exit"
            else -> return@map node
        }
        node.copy(attrs = node.attrs + mapOf("role" to role, "loop" to loop.id))
    })
}
