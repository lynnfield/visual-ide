package com.genovich.visualide

import com.genovich.visualide.actions.Action
import com.genovich.visualide.actions.ActionDefinition
import com.genovich.visualide.actions.ActionLayout
import com.genovich.visualide.actions.Branch
import com.genovich.visualide.actions.Construct
import com.genovich.visualide.actions.ConstructKind
import com.genovich.visualide.actions.Passing
import com.genovich.visualide.actions.Ref
import com.genovich.visualide.actions.Show
import com.genovich.visualide.actions.StateLoop
import com.genovich.visualide.actions.Tuple
import com.genovich.visualide.actions.LoopKind
import com.genovich.visualide.actions.ScopeKind
import com.genovich.visualide.analysis.FunctionSignature
import com.genovich.visualide.analysis.TypeShape

/** What the palette infers for the real `com.genovich.components.whileActive`. */
val WHILE_ACTIVE = ScopeKind("com.genovich.components.whileActive", ScopeKind.Returns.Nothing)

/** What the palette infers for the real `updateLoopUntil` / `OneOf`. */
val UPDATE_LOOP_UNTIL = LoopKind(
    fqName = "com.genovich.components.updateLoopUntil",
    again = ConstructKind("com.genovich.components.OneOf.First", isGeneric = true),
    exit = ConstructKind("com.genovich.components.OneOf.Second", isGeneric = true),
)

/** A top-level function's signature, defaulting to the `whileActive` shape. */
fun signature(
    fqName: String = "lib.f",
    isPublic: Boolean = true,
    isInline: Boolean = true,
    parameters: List<TypeShape> = listOf(TypeShape.Function(0, TypeShape.Other("kotlin.Unit"))),
    returnType: TypeShape = TypeShape.Nothing,
) = FunctionSignature(
    fqName = fqName,
    isPublic = isPublic,
    isInline = isInline,
    isTopLevel = true,
    isExtension = false,
    typeParameters = emptyList(),
    valueParameters = parameters.mapIndexed { i, type -> FunctionSignature.Parameter("p$i", type) },
    returnType = returnType,
)

private fun finishTurn(vararg tail: ActionLayout) = Passing(listOf(Action("showResult")) + tail)

/** GuessGame as the engine parses it from demo/GuessGameDemo. */
@OptIn(kotlin.uuid.ExperimentalUuidApi::class)
val GUESS_GAME = ActionDefinition(
    name = "GuessGame",
    body = StateLoop(
        UPDATE_LOOP_UNTIL,
        Passing(
            listOf(
                Action("askGuess"),
                Tuple(Ref("state"), Ref("step1")),
                Action("compare"),
                Branch(
                    listOf(
                        Branch.Case("specimen.TooLow", finishTurn(Ref("state"), Construct(UPDATE_LOOP_UNTIL.again))),
                        Branch.Case("specimen.TooHigh", finishTurn(Ref("state"), Construct(UPDATE_LOOP_UNTIL.again))),
                        Branch.Case("specimen.Correct", finishTurn(Construct(UPDATE_LOOP_UNTIL.exit))),
                    ),
                ),
            ),
        ),
    ),
    portDefaults = mapOf("askGuess" to Show, "showResult" to Show),
)

/** [GUESS_GAME] with the real types the demo's class declares (`docs/port-types.md`). */
@OptIn(kotlin.uuid.ExperimentalUuidApi::class)
val GUESS_GAME_TYPED = GUESS_GAME.copy(
    declaredTypes = com.genovich.visualide.analysis.DeclaredTypes(
        typeParameters = emptyList(),
        inputType = "kotlin.Int",
        outputType = "kotlin.Unit",
        ports = linkedMapOf(
            "askGuess" to ("kotlin.Int" to "kotlin.Int"),
            "compare" to ("kotlin.Pair<kotlin.Int, kotlin.Int>" to "specimen.Comparison"),
            "showResult" to ("specimen.Comparison" to "kotlin.Unit"),
        ),
    ),
)
