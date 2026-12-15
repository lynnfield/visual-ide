package com.genovich.visualide

import com.genovich.visualide.actions.ConstructKind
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
