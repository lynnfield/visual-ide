// The context-parameter `session.analyze` endpoint replacing it is new in 2.5; this keeps the
// same KaSession-receiver style as the plugin's KotlinAnalysis.
@file:Suppress("DEPRECATION")

package com.genovich.visualide.standalone

import com.genovich.visualide.analysis.Call
import com.genovich.visualide.analysis.ClassInfo
import com.genovich.visualide.analysis.DeclaredTypes
import com.genovich.visualide.analysis.Expr
import com.genovich.visualide.analysis.ExprStmt
import com.genovich.visualide.analysis.FunctionInfo
import com.genovich.visualide.analysis.FunctionSignature
import com.genovich.visualide.analysis.Lambda
import com.genovich.visualide.analysis.Opaque
import com.genovich.visualide.analysis.QualifiedCall
import com.genovich.visualide.analysis.Reference
import com.genovich.visualide.analysis.SealedCase
import com.genovich.visualide.analysis.Stmt
import com.genovich.visualide.analysis.TypeShape
import com.genovich.visualide.analysis.ValStmt
import com.genovich.visualide.analysis.WhenCase
import com.genovich.visualide.analysis.WhenExpr
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotationValue
import org.jetbrains.kotlin.analysis.api.base.KaConstantValue
import org.jetbrains.kotlin.analysis.api.renderer.types.impl.KaTypeRendererForSource
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.KaImplicitInvokeCall
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.signatures.KaFunctionSignature
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPackageSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolLocation
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolVisibility
import org.jetbrains.kotlin.analysis.api.symbols.markers.KaNamedSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.resolution.KtResolvable
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.parents
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclarationWithBody
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtReferenceExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtWhenConditionIsPattern
import org.jetbrains.kotlin.psi.KtWhenExpression
import org.jetbrains.kotlin.types.Variance

/**
 * The engine's second host adapter: `Kotlin PSI + standalone Analysis API → engine IR`, the
 * headless twin of the IntelliJ plugin's UAST-based `KotlinAnalysis`. Same IR out (design.md §4.5,
 * D12), no UAST and no IDE in. Resolution is reported as Kotlin FQNs throughout (`kotlin.run`, the
 * class FQN for a constructor), which is the IR's contract.
 */
@OptIn(KaExperimentalApi::class)
object StandaloneKotlinAnalysis {
    private val DIAGRAM = ClassId.fromString("com/genovich/components/Diagram")
    private val ACTION_TYPES = setOf(
        ClassId.fromString("com/genovich/components/Action"),
        ClassId.fromString("com/genovich/components/ActionBase"),
    )

    private val PAIR = ClassId.fromString("kotlin/Pair")
    private val STATE_FLOWS = setOf(
        ClassId.fromString("kotlinx/coroutines/flow/StateFlow"),
        ClassId.fromString("kotlinx/coroutines/flow/MutableStateFlow"),
    )
    private val UI_STATE = ClassId.fromString("com/genovich/components/UiState")

    fun parseClass(ktClass: KtClassOrObject): ClassInfo = analyze(ktClass) {
        val symbol = ktClass.symbol as? KaNamedClassSymbol
        ClassInfo(
            name = ktClass.name,
            superTypeQualifiedNames = symbol?.superTypes.orEmpty()
                .mapNotNull { (it as? KaClassType)?.classId?.asFqNameString() },
            invokeBody = ktClass.declarations
                .filterIsInstance<KtNamedFunction>()
                .firstOrNull { it.name == "invoke" }
                ?.let { invokeBodyOf(it) },
            diagramChecksum = symbol?.annotations?.get(DIAGRAM)?.firstOrNull()
                ?.arguments?.firstOrNull { it.name.asString() == "checksum" }
                ?.let { ((it.expression as? KaAnnotationValue.ConstantValue)?.value as? KaConstantValue.StringValue)?.value },
            declaredTypes = symbol?.let { declaredTypesOf(it) },
        )
    }

    /**
     * The class's own types (M4): its type parameters, the `Action<In, Out>` (or `ActionBase`) it
     * extends, and every primary-constructor parameter that is a port ([portOf]). Null when it
     * doesn't extend `Action` with both type arguments.
     */
    private fun KaSession.declaredTypesOf(symbol: KaNamedClassSymbol): DeclaredTypes? {
        val (inputType, outputType) = symbol.superTypes
            .filterIsInstance<KaClassType>()
            .firstOrNull { it.classId in ACTION_TYPES }
            ?.let { actionTypesOf(it) }
            ?: return null
        val ports = symbol.declaredMemberScope.constructors
            .firstOrNull { it.isPrimary }
            ?.valueParameters.orEmpty()
            .mapNotNull { parameter -> portOf(parameter.returnType)?.let { parameter.name.asString() to it } }
        return DeclaredTypes(
            typeParameters = symbol.typeParameters.map { it.name.asString() },
            inputType = inputType,
            outputType = outputType,
            ports = ports.associateTo(LinkedHashMap()) { (name, port) -> name to port.types },
            nonActionPorts = ports.filterNot { (_, port) -> port.isAction }.mapTo(LinkedHashSet()) { (name, _) -> name },
        )
    }

    /** `Pair<port, StateFlow<UiState<…>?>>`: see [FunctionInfo.Parameter.isShownPair]. */
    private fun KaSession.isShownPair(type: KaType): Boolean {
        val (port, flow) = (type as? KaClassType)?.takeIf { it.classId == PAIR }
            ?.typeArguments?.map { it.type }?.takeIf { it.size == 2 } ?: return false
        if (port == null || portOf(port) == null) return false
        val state = (flow as? KaClassType)?.takeIf { it.classId in STATE_FLOWS }?.typeArguments?.singleOrNull()?.type
        return (state as? KaClassType)?.classId == UI_STATE
    }

    private class Port(val types: Pair<String, String>, val isAction: Boolean)

    /**
     * [type] as a port: `Action`/`ActionBase`, or anything else a flow calls and waits for: a
     * `suspend` function type, or a class with a `suspend operator fun invoke` (a project's own
     * `fun interface`, a concrete `Action` class). Recognized by that shape, no name but the
     * library's own. Without an input it takes `Unit`; several inputs show as `(A, B)`, and a call
     * with them doesn't parse ([com.genovich.visualide.actions.Action]).
     */
    private fun KaSession.portOf(type: KaType): Port? {
        if (type !is KaClassType) return null
        if (type.classId in ACTION_TYPES) return actionTypesOf(type)?.let { Port(it, isAction = true) }
        val (inputs, output) = when (type) {
            is KaFunctionType -> if (type.isSuspend && !type.hasReceiver) type.parameterTypes to type.returnType else return null
            else -> type.scope?.getCallableSignatures { it.asString() == "invoke" }.orEmpty()
                .filterIsInstance<KaFunctionSignature<*>>()
                .firstOrNull { (it.symbol as? KaNamedFunctionSymbol)?.run { isSuspend && isOperator } == true }
                ?.let { invoke -> invoke.valueParameters.map { it.returnType } to invoke.returnType }
                ?: return null
        }
        val input = when (inputs.size) {
            0 -> "kotlin.Unit"
            1 -> sourceTextOf(inputs.single())
            else -> inputs.joinToString(prefix = "(", postfix = ")") { sourceTextOf(it) }
        }
        return Port(input to sourceTextOf(output), isAction = false)
    }

    private fun KaSession.actionTypesOf(action: KaClassType): Pair<String, String>? {
        val (input, output) = action.typeArguments.takeIf { it.size == 2 }
            ?.map { it.type ?: return null }
            ?: return null
        return sourceTextOf(input) to sourceTextOf(output)
    }

    /** Kotlin source for [type], classes fully qualified (`kotlin.Pair<kotlin.Int, T1>`). */
    private fun KaSession.sourceTextOf(type: KaType): String =
        type.render(KaTypeRendererForSource.WITH_QUALIFIED_NAMES, position = Variance.INVARIANT)

    fun parseFunction(function: KtNamedFunction): FunctionInfo = FunctionInfo(
        name = function.name,
        parameters = function.valueParameters.map { parameter ->
            FunctionInfo.Parameter(
                parameter.name,
                parameter.defaultValue?.let { toExpr(it) },
                isShownPair = analyze(parameter) { isShownPair(parameter.symbol.returnType) },
            )
        },
        bodyExpression = invokeBodyOf(function),
    )

    /**
     * `= expr` is that expression; `{ return expr }` too, and `{ expr }` in a `Unit` function, which
     * needs no `return`. A longer block (`{ wait(Unit); return loop(…) }`)
     * reads as the `run { }` it means, its statements the steps, so none is dropped.
     */
    private fun invokeBodyOf(function: KtDeclarationWithBody): Expr? =
        when (val body = function.bodyExpression) {
            is KtBlockExpression -> when {
                body.statements.size > 1 || body.statements.singleOrNull() is KtProperty -> analyze(body) {
                    Call(
                        sourceText = body.text,
                        resolvedName = "run",
                        resolvedQualifiedName = "kotlin.run",
                        methodName = "run",
                        receiver = null,
                        arguments = listOf(Lambda(body.text, body.statements.map { toStmt(it) })),
                    )
                }
                else -> body.statements.singleOrNull()
                    ?.let { if (it is KtReturnExpression) it.returnedExpression else it }
                    ?.let { toExpr(it) }
            }
            null -> null
            else -> toExpr(body)
        }

    fun toExpr(expression: KtExpression): Expr = analyze(expression) { toExprIn(expression) }

    private fun KaSession.toExprIn(expression: KtExpression): Expr {
        val sourceText = expression.text
        return when (expression) {
            is KtParenthesizedExpression -> expression.expression?.let { toExprIn(it) }
                ?: Reference(sourceText, null, null)

            is KtDotQualifiedExpression -> {
                val selector = expression.selectorExpression
                val resolved = selector?.let { resolvedSymbolOf(it) }
                QualifiedCall(
                    sourceText = sourceText,
                    resolvedName = nameOf(resolved),
                    resolvedQualifiedName = kotlinFqNameOf(resolved),
                    receiver = toExprIn(expression.receiverExpression),
                    selector = selector?.let { toExprIn(it) } ?: Reference(sourceText, null, null),
                )
            }

            is KtCallExpression -> callExpr(expression, expression.resolveCall())

            is KtLambdaExpression -> Lambda(
                sourceText = sourceText,
                parameterNames = expression.valueParameters.mapNotNull { it.name },
                statements = expression.bodyExpression?.statements.orEmpty().map { toStmt(it) },
            )

            is KtWhenExpression -> {
                val subject = expression.subjectVariable
                WhenExpr(
                    sourceText = sourceText,
                    subjectName = subject?.name,
                    subjectInitializer = subject?.initializer?.let { toExprIn(it) },
                    subject = if (subject == null) expression.subjectExpression?.let { toExprIn(it) } else null,
                    cases = expression.entries.map { entry ->
                        val isPattern = entry.conditions.singleOrNull() as? KtWhenConditionIsPattern
                        val caseType = isPattern?.typeReference?.let { (it.type as? KaClassType)?.classId?.asFqNameString() }
                        val body = entry.expression
                        WhenCase(
                            sourceText = entry.text,
                            caseTypeQualifiedName = caseType,
                            statements = when (body) {
                                is KtBlockExpression -> body.statements.map { toStmt(it) }
                                null -> emptyList()
                                else -> listOf(ExprStmt(body.text, toExprIn(body)))
                            },
                        )
                    },
                )
            }

            // A name (or `this`): resolved, so `Ref` can read it. Anything else the IR has no shape
            // for (an infix call, an operator, an `if`) stays unresolved, so no node accepts it:
            // `a to b` resolves to `kotlin.to` and would otherwise read as `Ref("to")`.
            is KtSimpleNameExpression, is KtThisExpression -> {
                val resolved = resolvedSymbolOf(expression)
                Reference(sourceText, nameOf(resolved), kotlinFqNameOf(resolved))
            }

            // No shape for it, but the calls inside are kept: a port call in `x in getFavorites(Unit)`
            // must not vanish with the operator around it.
            else -> Opaque(
                sourceText,
                expression.collectDescendantsOfType<KtCallExpression> { call ->
                    call.parents.takeWhile { it != expression }.none { it is KtCallExpression }
                }.map { toExprIn(it) },
            )
        }
    }

    private fun KaSession.callExpr(expression: KtCallExpression, call: KaFunctionCall<*>?): Call {
        val symbol = call?.symbol
        val isImplicitInvoke = call is KaImplicitInvokeCall
        return Call(
            sourceText = expression.text,
            resolvedName = nameOf(symbol),
            resolvedQualifiedName = kotlinFqNameOf(symbol),
            methodName = if (isImplicitInvoke) "invoke" else expression.calleeExpression?.text?.removeSurrounding("`"),
            // UAST reports `port(x)` as `port.invoke(x)`: the callee is the receiver.
            receiver = if (isImplicitInvoke) expression.calleeExpression?.let { toExprIn(it) } else null,
            arguments = expression.valueArguments.mapNotNull { it.getArgumentExpression() }.map { toExprIn(it) },
            argumentNames = expression.valueArguments.filter { it.getArgumentExpression() != null }
                .map { it.getArgumentName()?.asName?.asString() },
            signature = when (symbol) {
                is KaNamedFunctionSymbol -> signatureOf(symbol)
                is KaConstructorSymbol -> signatureOf(symbol)
                else -> null
            },
        )
    }

    private fun KaSession.toStmt(expression: KtExpression): Stmt = when {
        expression is KtProperty && expression.initializer != null ->
            ValStmt(expression.text, expression.name!!, toExprIn(expression.initializer!!))

        expression is KtReturnExpression ->
            ExprStmt(expression.text, toExprIn(expression.returnedExpression ?: expression))

        else -> ExprStmt(expression.text, toExprIn(expression))
    }

    private fun KaSession.resolvedSymbolOf(expression: KtExpression): KaSymbol? = when (expression) {
        is KtCallExpression -> expression.resolveCall()?.symbol
        is KtResolvable -> expression.resolveSymbol()
        else -> null
    }

    private fun nameOf(symbol: KaSymbol?): String? = when (symbol) {
        is KaConstructorSymbol -> symbol.containingClassId?.shortClassName?.asString()
        is KaNamedSymbol -> symbol.name.asString()
        is KaPackageSymbol -> symbol.fqName.shortName().asString()
        else -> null
    }

    private fun kotlinFqNameOf(symbol: KaSymbol?): String? = when (symbol) {
        is KaConstructorSymbol -> symbol.containingClassId?.asFqNameString()
        is KaCallableSymbol -> symbol.callableId?.asSingleFqName()?.asString()
        is KaNamedClassSymbol -> symbol.classId?.asFqNameString()
        is KaPackageSymbol -> symbol.fqName.asString()
        else -> null
    }

    // ---- Palette discovery: no stub index headless, so walk the library packages' scopes. ----

    /**
     * Every inline top-level function in [packages] (outside the Kotlin stdlib), and every one with
     * three or more parameters (a race isn't inline), that could be a node kind, as seen from [anchor]'s module: the raw material for `NodePalette.of`. `internal`
     * ones are skipped here already; `NodePalette` would drop them anyway ([FunctionSignature.isPublic]).
     */
    fun discoverTopLevelFunctions(anchor: KtElement, packages: Collection<String>): List<FunctionSignature> =
        analyze(anchor) {
            packages
                .filterNot { it == "kotlin" || it.startsWith("kotlin.") }
                .mapNotNull { findPackage(FqName(it)) }
                .flatMap { it.packageScope.callables.filterIsInstance<KaNamedFunctionSymbol>().toList() }
                // Scope calls and loops are inline with one or two parameters; a race takes three or more.
                .filter { (it.isInline && it.valueParameters.size in 1..2 || it.valueParameters.size >= 3) && it.isPublicApi() }
                .mapNotNull { signatureOf(it) }
                .distinct()
        }

    // ---- Signatures: the same as the plugin's KotlinAnalysis, which already used the Analysis API. ----

    private fun KaCallableSymbol.isPublicApi(): Boolean =
        visibility == KaSymbolVisibility.PUBLIC || visibility == KaSymbolVisibility.PROTECTED

    private fun KaSession.signatureOf(symbol: KaNamedFunctionSymbol): FunctionSignature? {
        val fqName = symbol.callableId?.asSingleFqName()?.asString() ?: return null
        return FunctionSignature(
            fqName = fqName,
            isPublic = symbol.isPublicApi(),
            isInline = symbol.isInline,
            isTopLevel = symbol.location == KaSymbolLocation.TOP_LEVEL,
            isExtension = symbol.isExtension,
            typeParameters = symbol.typeParameters.map { it.name.asString() },
            valueParameters = symbol.valueParameters.map { parameter ->
                FunctionSignature.Parameter(parameter.name.asString(), typeShapeOf(parameter.returnType), parameter.isVararg)
            },
            returnType = typeShapeOf(symbol.returnType),
        )
    }

    private fun KaSession.signatureOf(symbol: KaConstructorSymbol): FunctionSignature? {
        val classId = symbol.containingClassId ?: return null
        return FunctionSignature(
            fqName = classId.asFqNameString(),
            isPublic = symbol.isPublicApi(),
            isInline = false,
            isTopLevel = false,
            isExtension = false,
            typeParameters = symbol.typeParameters.map { it.name.asString() },
            valueParameters = symbol.valueParameters.map { parameter ->
                FunctionSignature.Parameter(parameter.name.asString(), typeShapeOf(parameter.returnType), parameter.isVararg)
            },
            returnType = typeShapeOf(symbol.returnType),
            isConstructor = true,
        )
    }

    private fun KaSession.typeShapeOf(type: KaType, expandSealed: Boolean = false): TypeShape = when {
        type.isNothingType -> TypeShape.Nothing
        type is KaTypeParameterType -> TypeShape.TypeParameter(type.name.asString())
        type is KaFunctionType && !type.hasReceiver ->
            TypeShape.Function(type.parameterTypes.size, typeShapeOf(type.returnType, expandSealed = true))
        type is KaClassType -> TypeShape.Class(
            fqName = type.classId.asFqNameString(),
            typeArguments = type.typeArguments.map { argument ->
                argument.type?.let { typeShapeOf(it) } ?: TypeShape.Other("*")
            },
            sealedCases = if (expandSealed) sealedCasesOf(type) else emptyList(),
        )
        else -> TypeShape.Other(type.toString())
    }

    private fun KaSession.sealedCasesOf(type: KaClassType): List<SealedCase> {
        val sealedClass = type.symbol as? KaNamedClassSymbol ?: return emptyList()
        if (sealedClass.modality != KaSymbolModality.SEALED) return emptyList()
        return sealedClass.sealedClassInheritors.map { case ->
            val superType = case.superTypes
                .filterIsInstance<KaClassType>()
                .firstOrNull { it.classId == type.classId }
            SealedCase(
                fqName = case.classId?.asFqNameString() ?: case.name.asString(),
                typeParameters = case.typeParameters.map { it.name.asString() },
                superTypeArguments = superType?.typeArguments
                    ?.map { argument -> argument.type?.let { typeShapeOf(it) } ?: TypeShape.Other("*") }
                    .orEmpty(),
                constructorParameter = case.declaredMemberScope.constructors
                    .firstOrNull { it.isPrimary }
                    ?.valueParameters
                    ?.singleOrNull()
                    ?.let { typeShapeOf(it.returnType) },
            )
        }
    }
}
