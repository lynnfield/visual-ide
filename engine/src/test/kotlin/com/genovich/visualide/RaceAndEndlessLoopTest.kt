package com.genovich.visualide

import com.genovich.visualide.actions.Action
import com.genovich.visualide.actions.ActionDefinition
import com.genovich.visualide.actions.ActionLayout
import com.genovich.visualide.actions.Literal
import com.genovich.visualide.actions.flowing
import com.genovich.visualide.actions.EndlessLoop
import com.genovich.visualide.actions.EndlessLoopKind
import com.genovich.visualide.actions.NodePalette
import com.genovich.visualide.actions.Passing
import com.genovich.visualide.actions.Race
import com.genovich.visualide.actions.RaceKind
import com.genovich.visualide.actions.Ref
import com.genovich.visualide.actions.ScopeCall
import com.genovich.visualide.actions.ScopeKind
import com.genovich.visualide.actions.StateLoop
import com.genovich.visualide.actions.LoopKind
import com.genovich.visualide.analysis.Call
import com.genovich.visualide.analysis.Expr
import com.genovich.visualide.analysis.ExprStmt
import com.genovich.visualide.analysis.FunctionSignature
import com.genovich.visualide.analysis.Lambda
import com.genovich.visualide.analysis.Reference
import com.genovich.visualide.analysis.TypeShape
import com.genovich.visualide.graph.FlowGraph
import com.genovich.visualide.types.TYPE_NOTHING
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

/**
 * The two library shapes JetNews needed (M6): `parallel(input, { … }, { … })`, a race, and
 * `updateLoop(initial) { state -> … }`, a loop that never returns. Signatures mirror the real
 * components 0.2.0 declarations; the adapters' tests cover discovery from the jars.
 */
@OptIn(kotlin.uuid.ExperimentalUuidApi::class)
class RaceAndEndlessLoopTest {

    private val i = TypeShape.TypeParameter("Input")
    private val o = TypeShape.TypeParameter("Output")
    private val t = TypeShape.TypeParameter("T")

    /** `suspend fun <Input, Output> parallel(input, fun1, fun2, vararg others): Output`. */
    private fun parallelSignature(vararg: Boolean = true, arrayVararg: Boolean = false) = FunctionSignature(
        fqName = PARALLEL.fqName,
        isPublic = true,
        isInline = false,
        isTopLevel = true,
        isExtension = false,
        typeParameters = listOf("Input", "Output"),
        valueParameters = listOfNotNull(
            FunctionSignature.Parameter("input", i),
            FunctionSignature.Parameter("fun1", TypeShape.Function(1, o)),
            FunctionSignature.Parameter("fun2", TypeShape.Function(1, o)),
            if (vararg) FunctionSignature.Parameter(
                "others",
                TypeShape.Function(1, o).let { if (arrayVararg) TypeShape.Class("kotlin.Array", listOf(it)) else it },
                isVararg = true,
            ) else null,
        ),
        returnType = o,
    )

    /** `suspend inline fun <T> updateLoop(initial: T, step: (T) -> T): Nothing`. */
    private val updateLoopSignature = signature(
        fqName = UPDATE_LOOP.fqName,
        parameters = listOf(t, TypeShape.Function(1, t)),
        returnType = TypeShape.Nothing,
    )

    @Test
    fun raceShapeRules() {
        assertThat(RaceKind.of(parallelSignature())).isEqualTo(PARALLEL)
        assertThat(RaceKind.of(parallelSignature(vararg = true, arrayVararg = true))).isEqualTo(PARALLEL)
        // The fixed two-branch overload: input and only two lambdas.
        assertThat(RaceKind.of(parallelSignature(vararg = false))).isEqualTo(PARALLEL)
        // Branches that don't return the race's result, or a result that is the input: not a race.
        assertThat(RaceKind.of(parallelSignature().copy(returnType = i))).isNull()
        assertThat(RaceKind.of(parallelSignature().copy(returnType = TypeShape.Other("kotlin.Int")))).isNull()
        assertThat(RaceKind.of(parallelSignature().copy(fqName = "kotlin.parallel"))).isNull()
        // Neither a scope call nor a loop.
        assertThat(ScopeKind.of(parallelSignature())).isNull()
        assertThat(LoopKind.of(parallelSignature())).isNull()
    }

    @Test
    fun endlessLoopShapeRules() {
        assertThat(EndlessLoopKind.of(updateLoopSignature)).isEqualTo(UPDATE_LOOP)
        assertThat(EndlessLoopKind.of(updateLoopSignature.copy(isInline = false))).isNull()
        assertThat(EndlessLoopKind.of(updateLoopSignature.copy(returnType = t))).isNull()
        assertThat(LoopKind.of(updateLoopSignature)).isNull()
        assertThat(ScopeKind.of(updateLoopSignature)).isNull()
        assertThat(NodePalette.of(listOf(updateLoopSignature, parallelSignature())))
            .isEqualTo(NodePalette(emptyList(), emptyList(), listOf(UPDATE_LOOP), listOf(PARALLEL)))
    }

    private fun port(name: String, argument: String) = Call(
        sourceText = "$name($argument)",
        resolvedName = "invoke",
        resolvedQualifiedName = "com.genovich.components.Action.invoke",
        methodName = "invoke",
        receiver = Reference(name, name, null),
        arguments = listOf(Reference(argument, argument, null)),
    )

    private fun lambda(body: Expr, vararg parameters: String) =
        Lambda("{ … }", listOf(ExprStmt(body.sourceText, body)), parameters.toList())

    private fun call(fqName: String, signature: FunctionSignature, vararg arguments: Expr) = Call(
        sourceText = "${fqName.substringAfterLast('.')}(…)",
        resolvedName = fqName.substringAfterLast('.'),
        resolvedQualifiedName = fqName,
        methodName = fqName.substringAfterLast('.'),
        receiver = null,
        arguments = arguments.toList(),
        signature = signature,
    )

    /** ArticleFeature in JetNews: `parallel(input, { postId -> content(postId) }, { close(Unit) })`. */
    @Test
    fun raceParsesAsWritten() {
        val expression = call(
            PARALLEL.fqName, parallelSignature(),
            Reference("input", "input", null),
            lambda(port("content", "postId"), "postId"),
            lambda(port("close", "Unit")),
        )
        val race = ActionLayout.parse(expression).getOrThrow()?.flowing("input")
        assertThat(race).isEqualTo(Race(PARALLEL, listOf(Action("content"), Passing(listOf(Literal(Literal.UNIT), Action("close")))), parameterNames = listOf("postId", "it")))
        // The branch keeps its parameter's name, so a body that reads it still compiles regenerated.
        assertThat(race!!.generate("input")).contains("{ postId ->")
    }

    /** ShowArticle in JetNews: `updateLoop(Unit) { state -> … }`, the step's result being the next state. */
    @Test
    fun endlessLoopParsesAsWritten() {
        val expression = call(
            UPDATE_LOOP.fqName, updateLoopSignature,
            Reference("input", "input", null),
            lambda(port("show", "state"), "state"),
        )
        assertThat(ActionLayout.parse(expression).getOrThrow()?.flowing("input")).isEqualTo(EndlessLoop(UPDATE_LOOP, Action("show")))
    }

    private val root = EndlessLoop(
        UPDATE_LOOP,
        Race(PARALLEL, listOf(Action("refresh"), ScopeCall(WHILE_ACTIVE, Passing(listOf(Action("showHome"), Ref("state")))))),
    )

    @Test
    fun generatesCanonicalCode() {
        val layout = EndlessLoop(UPDATE_LOOP, Race(PARALLEL, listOf(Action("refresh"), ScopeCall(WHILE_ACTIVE, Action("showHome")))))
        assertThat(layout.generate("input")).isEqualTo(
            """
            |com.genovich.components.updateLoop(input) { state ->
            |    com.genovich.components.parallel(
            |        state,
            |        {
            |            `refresh`(it)
            |        },
            |        {
            |            com.genovich.components.whileActive {
            |                `showHome`(it)
            |            }
            |        },
            |    )
            |}
            """.trimMargin()
        )
    }

    @Test
    fun typesFlowThroughBothNodes() {
        val definition = ActionDefinition(name = "Home", body = root)
        val signature = definition.signature()
        assertThat(signature.outputType).isEqualTo(TYPE_NOTHING)
        // Both branches see the loop's state; the race returns the refresh branch's result (the
        // other never returns), which is the loop's next state.
        val (refreshIn, refreshOut) = signature.ports.getValue("refresh")
        assertThat(refreshIn).isEqualTo(signature.inputType)
        assertThat(signature.ports.getValue("showHome").first).isEqualTo(signature.inputType)
        assertThat(refreshOut).isNotEqualTo(TYPE_NOTHING)
    }

    @Test
    fun graphShowsBranchesAndTheLoop() {
        val graph = FlowGraph.definitionOf(ActionDefinition(name = "Home", body = root))
        val byId = graph.nodes.associateBy { it.id }
        assertThat(byId.getValue("0").kind).isEqualTo("EndlessLoop")
        assertThat(byId.getValue("0").attrs["binds"]).isEqualTo("state")
        assertThat(byId.getValue("0.0").kind).isEqualTo("Race")
        assertThat(byId.getValue("0.0").children).containsExactly("0.0.0", "0.0.1")
        assertThat(byId.getValue("0.0.1").slot).isEqualTo("branch 2")
        // The Ref to `state` inside a branch points back at the loop.
        assertThat(graph.edges).contains(FlowGraph.Edge("0", "0.0.1.0.1", "value", "state"))
    }

    companion object {
        val PARALLEL = RaceKind("com.genovich.components.parallel")
        val UPDATE_LOOP = EndlessLoopKind("com.genovich.components.updateLoop")
    }
}
