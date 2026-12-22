package com.genovich.visualide

import com.genovich.visualide.actions.Action
import com.genovich.visualide.actions.ActionDefinition
import com.genovich.visualide.actions.ActionLayout
import com.genovich.visualide.actions.Copy
import com.genovich.visualide.actions.Passing
import com.genovich.visualide.actions.Project
import com.genovich.visualide.actions.Ref
import com.genovich.visualide.analysis.Call
import com.genovich.visualide.analysis.FunctionSignature
import com.genovich.visualide.analysis.QualifiedCall
import com.genovich.visualide.analysis.Reference
import com.genovich.visualide.analysis.TypeShape
import com.genovich.visualide.graph.FlowGraph
import com.genovich.visualide.run.Journal
import com.genovich.visualide.run.RunTrace
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

@OptIn(kotlin.uuid.ExperimentalUuidApi::class)
class CopyTest {

    private fun copyCall(argumentNames: List<String?>, returns: String = "app.Form") = QualifiedCall(
        sourceText = "form.copy(…)",
        resolvedName = "copy",
        resolvedQualifiedName = "app.Form.copy",
        receiver = Reference("form", "form", null),
        selector = Call(
            sourceText = "copy(…)",
            resolvedName = "copy",
            resolvedQualifiedName = "app.Form.copy",
            methodName = "copy",
            receiver = null,
            arguments = listOf(Reference("link", "link", null)),
            signature = FunctionSignature(
                fqName = "app.Form.copy", isPublic = true, isInline = false, isTopLevel = false, isExtension = false,
                typeParameters = emptyList(), valueParameters = emptyList(), returnType = TypeShape.Class(returns, emptyList()),
            ),
            argumentNames = argumentNames,
        ),
    )

    @Test
    fun readsADataClassCopyByShape() {
        assertThat(ActionLayout.parse(copyCall(listOf("link"))).getOrThrow())
            .isEqualTo(Copy(Ref("form"), listOf(Copy.Field("link", Ref("link")))))
        assertThat(Copy.parse(copyCall(listOf(null))).isFailure).describedAs("a field without a name").isTrue()
        assertThat(Copy.parse(copyCall(emptyList())).isFailure).describedAs("a host that doesn't report names").isTrue()
        assertThat(Copy.parse(copyCall(listOf("link"), returns = "kotlin.Unit")).isFailure).describedAs("some other `copy`").isTrue()
    }

    @Test
    fun aRecordedRunReachesThePortsInsideAField() {
        val definition = ActionDefinition(
            "EditLink",
            Copy(Ref("input"), listOf(Copy.Field("link", Passing(listOf(Project("link"), Action("editLink")))))),
        )
        val text = { value: String -> Journal.Value("kotlin.String", value) }
        val journal = Journal("app.EditLink", text("Form"), text("Form2"), listOf(Journal.Call("editLink", text("a"), text("b"))))
        val trace = RunTrace.of(FlowGraph.definitionOf(definition), journal)
        assertThat(trace.status).isEqualTo(RunTrace.Status.Finished)
        assertThat(trace.calls.map { it.nodeId }).containsExactly("0.1.1")
    }
}
