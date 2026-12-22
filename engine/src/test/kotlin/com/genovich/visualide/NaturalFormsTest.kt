package com.genovich.visualide

import com.genovich.visualide.actions.Action
import com.genovich.visualide.actions.ActionDefinition
import com.genovich.visualide.actions.ActionLayout
import com.genovich.visualide.actions.Branch
import com.genovich.visualide.actions.Construct
import com.genovich.visualide.actions.ConstructKind
import com.genovich.visualide.actions.EndlessLoop
import com.genovich.visualide.actions.Passing
import com.genovich.visualide.actions.Project
import com.genovich.visualide.actions.Literal
import com.genovich.visualide.actions.Ref
import com.genovich.visualide.actions.flowing
import com.genovich.visualide.analysis.Call
import com.genovich.visualide.analysis.Expr
import com.genovich.visualide.analysis.ExprStmt
import com.genovich.visualide.analysis.FunctionSignature
import com.genovich.visualide.analysis.Lambda
import com.genovich.visualide.analysis.Opaque
import com.genovich.visualide.analysis.QualifiedCall
import com.genovich.visualide.analysis.Reference
import com.genovich.visualide.analysis.TypeShape
import com.genovich.visualide.analysis.ValStmt
import com.genovich.visualide.analysis.WhenCase
import com.genovich.visualide.analysis.WhenExpr
import com.genovich.visualide.graph.FlowGraph
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

/**
 * The forms JetNews was written in (M6 step 2): a nested call `f(g(x))`, a property read
 * `loaded.first`, `when (x)` with block arms, steps named by the code, loop parameters named
 * freely, and a port call hidden in an operator, which must fail rather than vanish.
 */
@OptIn(kotlin.uuid.ExperimentalUuidApi::class)
class NaturalFormsTest {

    private fun name(n: String) = Reference(n, n, null)

    private fun port(name: String, argument: Expr) = Call(
        sourceText = "$name(${argument.sourceText})",
        resolvedName = "invoke",
        resolvedQualifiedName = "com.genovich.components.Action.invoke",
        methodName = "invoke",
        receiver = name(name),
        arguments = listOf(argument),
    )

    private fun property(receiver: Expr, property: String) = QualifiedCall(
        sourceText = "${receiver.sourceText}.$property",
        resolvedName = property,
        resolvedQualifiedName = "com.genovich.components.OneOf.First.$property",
        receiver = receiver,
        selector = Reference(property, property, "com.genovich.components.OneOf.First.$property"),
    )

    private val first = ConstructKind("com.genovich.components.OneOf.First", isGeneric = true)

    private fun construct(argument: Expr) = Call(
        sourceText = "OneOf.First(${argument.sourceText})",
        resolvedName = "First",
        resolvedQualifiedName = first.fqName,
        methodName = "First",
        receiver = null,
        arguments = listOf(argument),
        signature = FunctionSignature(
            fqName = first.fqName, isPublic = true, isInline = false, isTopLevel = false, isExtension = false,
            typeParameters = listOf("T"),
            valueParameters = listOf(FunctionSignature.Parameter("first", TypeShape.TypeParameter("T"))),
            returnType = TypeShape.Class(first.fqName, listOf(TypeShape.TypeParameter("T"))),
            isConstructor = true,
        ),
    )

    /** Parsed as a definition body is: [flowing] names the value flowing in. */
    private fun parse(expression: Expr, flowing: String = "input") = ActionLayout.parse(expression).getOrThrow()!!.flowing(flowing)

    /** Every message in [error]'s causes and suppressed parser failures. */
    private fun messages(error: Throwable?): String =
        if (error == null) "" else listOf(error.message.orEmpty(), messages(error.cause))
            .plus(error.suppressed.map(::messages)).joinToString(" | ")

    @Test
    fun nestedCallIsTwoSteps() {
        assertThat(parse(port("f", port("g", name("x"))), "x"))
            .isEqualTo(Passing(listOf(Action("g"), Action("f"))))
        assertThat(parse(port("f", port("g", port("h", name("x")))), "x"))
            .isEqualTo(Passing(listOf(Action("h"), Action("g"), Action("f"))))
    }

    @Test
    fun propertyReadIsAProjection() {
        // `show(loaded.first)`: a name is the value flowing in, so the read is a step of its own.
        assertThat(parse(port("show", property(name("loaded"), "first")), "loaded"))
            .isEqualTo(Passing(listOf(Project("first"), Action("show"))))
        // `OneOf.First(show(x))`: the port, then the constructor.
        assertThat(parse(construct(port("show", name("x"))), "x"))
            .isEqualTo(Passing(listOf(Action("show"), Construct(first))))
        // A fully qualified name is not a read.
        val unit = QualifiedCall("kotlin.Unit", "Unit", "kotlin.Unit", name("kotlin"), Reference("Unit", "Unit", "kotlin.Unit"))
        assertThat(Project.parse(unit).isFailure).isTrue()
    }

    @Test
    fun aPortTakesOneInput() {
        // `load()`, a `suspend () -> Out` port, ignores the value flowing in.
        assertThat(parse(port("load", name("x")).copy(sourceText = "load()", arguments = emptyList())))
            .isEqualTo(Passing(listOf(Literal(Literal.UNIT), Action("load"))))
        // `remove(items, item)` has no second place for `item`: an error, not a dropped input.
        val two = port("remove", name("items")).copy(sourceText = "remove(items, item)", arguments = listOf(name("items"), name("item")))
        assertThat(messages(ActionLayout.parse(two).exceptionOrNull())).contains("`remove` is called with 2 inputs, a port takes one")
    }

    @Test
    fun portCallInsideAnOperatorFailsInsteadOfVanishing() {
        // `show(post.id in getFavorites(Unit))`: the IR has no operator, but keeps the call inside.
        val hidden = Opaque("post.id in getFavorites(Unit)", listOf(port("getFavorites", name("Unit"))))
        val error = ActionLayout.parse(port("show", hidden)).exceptionOrNull()
        assertThat(error).isNotNull()
        assertThat(generateSequence(error) { it.cause }.plus(error!!.suppressed.asSequence()).joinToString { it.message.orEmpty() })
            .contains("getFavorites")
        // Without a port call inside it still fails: the operator would vanish from the flow.
        assertThat(ActionLayout.parse(port("show", Opaque("1 + 2", emptyList()))).isFailure).isTrue()
        // A constant is a step of its own that ignores the value flowing in.
        assertThat(parse(port("show", Opaque("42", emptyList())))).isEqualTo(Passing(listOf(Literal("42"), Action("show"))))
    }

    private val state = "com.example.ArticleState"

    private fun articleState(vararg arguments: Expr) = Call(
        sourceText = "ArticleState(…)",
        resolvedName = "ArticleState",
        resolvedQualifiedName = state,
        methodName = "ArticleState",
        receiver = null,
        arguments = arguments.toList(),
        signature = FunctionSignature(
            fqName = state, isPublic = true, isInline = false, isTopLevel = false, isExtension = false,
            typeParameters = emptyList(),
            valueParameters = listOf(
                FunctionSignature.Parameter("post", TypeShape.Class("com.example.Post", emptyList())),
                FunctionSignature.Parameter("isFavorite", TypeShape.Class("kotlin.Boolean", emptyList())),
            ),
            returnType = TypeShape.Class(state, emptyList()),
            isConstructor = true,
        ),
    )

    /** ShowArticle: `val favorite = …; showArticle(ArticleState(post, favorite))`. */
    @Test
    fun constructorOfSeveralNamesIsAConstruct() {
        val kind = ConstructKind(state, isGeneric = false)
        assertThat(parse(port("showArticle", articleState(name("post"), name("favorite"))), "post"))
            .isEqualTo(Passing(listOf(Construct(kind, listOf(Ref("post"), Ref("favorite"))), Action("showArticle"))))
        assertThat(Construct(kind, listOf(Ref("post"), Ref("favorite"))).generate("input"))
            .isEqualTo("com.example.ArticleState(post, favorite)")
        // An argument the shape can't read fails, naming it, rather than vanishing.
        val error = ActionLayout.parse(articleState(name("post"), Opaque("post.id in favorites", emptyList()))).exceptionOrNull()
        assertThat(messages(error)).contains("post.id in favorites")
    }

    /** ShowHome's arm: `when (next) { is OneOf.First -> { article(next.first); posts }; is OneOf.Second -> next.second }`. */
    @Test
    fun unboundWhenWithBlockArms() {
        val expression = WhenExpr(
            sourceText = "when (next) { … }",
            subjectName = null,
            subjectInitializer = null,
            subject = name("next"),
            cases = listOf(
                WhenCase(
                    "is OneOf.First -> { … }", first.fqName,
                    listOf(ExprStmt("article(next.first)", port("article", property(name("next"), "first"))), ExprStmt("posts", name("posts"))),
                ),
                WhenCase("is OneOf.Second -> next.second", "com.genovich.components.OneOf.Second", listOf(ExprStmt("next.second", property(name("next"), "second")))),
            ),
        )
        assertThat(parse(expression, "next")).isEqualTo(
            Branch(
                listOf(
                    Branch.Case(first.fqName, Passing(listOf(Passing(listOf(Project("first"), Action("article"))), Ref("posts")))),
                    Branch.Case("com.genovich.components.OneOf.Second", Project("second")),
                ),
                subjectName = "next",
            )
        )
    }

    /** `when (val loaded = load(input)) { … }`: the subject's call runs first. */
    @Test
    fun boundSubjectThatCallsAPort() {
        val expression = WhenExpr(
            sourceText = "when (val loaded = load(input)) { … }",
            subjectName = "loaded",
            subjectInitializer = port("load", name("input")),
            cases = listOf(WhenCase("is OneOf.First -> OneOf.First(show(loaded.first))", first.fqName, listOf(ExprStmt("…", construct(port("show", property(name("loaded"), "first"))))))),
        )
        assertThat(parse(expression)).isEqualTo(
            Passing(listOf(Action("load"), Branch(listOf(Branch.Case(first.fqName, Passing(listOf(Project("first"), Action("show"), Construct(first))))), subjectName = "loaded")))
        )
    }

    /**
     * ShowArticle's branch: `{ post -> showArticle(post); toggleFavorite(post.id) }`. The second
     * statement reaches back past `showArticle`'s result to `post`: the Ref stays, so the graph
     * doesn't feed `toggleFavorite` the wrong value.
     */
    @Test
    fun nameThatReachesBackStaysARef() {
        val block = Passing.parseBlock(listOf(
            ExprStmt("showArticle(post)", port("showArticle", name("post"))),
            ExprStmt("toggleFavorite(post.id)", port("toggleFavorite", property(name("post"), "id"))),
        ))
        assertThat(block.flowing("post")).isEqualTo(
            Passing(listOf(Action("showArticle"), Passing(listOf(Ref("post"), Project("id"), Action("toggleFavorite")))))
        )
    }

    private val updateLoopSignature = signature(
        fqName = "com.genovich.components.updateLoop",
        parameters = listOf(TypeShape.TypeParameter("T"), TypeShape.Function(1, TypeShape.TypeParameter("T"))),
    )

    /** `updateLoop(input) { posts -> val next = refresh(posts); next }`: names kept, regenerated as written. */
    @Test
    fun namedStepsAndLoopParameterRoundTrip() {
        val expression = Call(
            "updateLoop(input) { posts -> … }", "updateLoop", "com.genovich.components.updateLoop", "updateLoop", null,
            listOf(
                name("input"),
                Lambda(
                    "{ posts -> … }",
                    listOf(ValStmt("val next = refresh(posts)", "next", port("refresh", name("posts"))), ValStmt("val shown = show(next)", "shown", port("show", name("next"))), ExprStmt("shown", name("shown"))),
                    parameterNames = listOf("posts"),
                ),
            ),
            signature = updateLoopSignature,
        )
        val parsed = parse(expression)
        assertThat(parsed).isEqualTo(
            EndlessLoop(
                RaceAndEndlessLoopTest.UPDATE_LOOP,
                Passing(listOf(Action("refresh"), Action("show")), bindings = listOf("next", "shown")),
                stateName = "posts",
            )
        )
        assertThat(parsed!!.generate("input")).isEqualTo(
            """
            |com.genovich.components.updateLoop(input) { posts ->
            |    run {
            |        val next = `refresh`(posts)
            |        val shown = `show`(next)
            |        shown
            |    }
            |}
            """.trimMargin()
        )
        // A Ref to a named step points at it in the graph.
        val withRef = EndlessLoop(
            RaceAndEndlessLoopTest.UPDATE_LOOP,
            Passing(listOf(Action("refresh"), Ref("posts"), Ref("next")), bindings = listOf("next")),
            stateName = "posts",
        )
        val graph = FlowGraph.definitionOf(ActionDefinition(name = "Home", body = withRef))
        assertThat(graph.edges).contains(
            FlowGraph.Edge("0", "0.0.1", "value", "posts"),
            FlowGraph.Edge("0.0.0", "0.0.2", "value", "next"),
        )
        assertThat(graph.nodes.first { it.id == "0.0" }.attrs["names"]).isEqualTo("next,step2,step3")
    }

    @Test
    fun canonicalNamesNormalizeAway() {
        assertThat(Passing.of(listOf(Action("a"), Action("b")), listOf("step1", "step2"))).isEqualTo(Passing(listOf(Action("a"), Action("b"))))
        assertThat(Passing.of(listOf(Action("a"), Action("b")), listOf("x", null)).bindings).containsExactly("x")
    }
}
