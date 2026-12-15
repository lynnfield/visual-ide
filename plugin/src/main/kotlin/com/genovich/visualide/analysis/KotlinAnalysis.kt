package com.genovich.visualide.analysis

import com.intellij.openapi.project.Project
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.stubs.StubIndex
import com.intellij.util.asSafely
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.singleFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolLocation
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolVisibility
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelFunctionFqnNameIndex
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.idea.base.psi.kotlinFqName
import org.jetbrains.kotlin.utils.addToStdlib.firstIsInstanceOrNull
import org.jetbrains.kotlin.utils.findIsInstanceAnd
import org.jetbrains.uast.UBinaryExpressionWithType
import org.jetbrains.uast.UBlockExpression
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UClass
import org.jetbrains.uast.UDeclarationsExpression
import org.jetbrains.uast.UExpression
import org.jetbrains.uast.ULambdaExpression
import org.jetbrains.uast.ULocalVariable
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.UQualifiedReferenceExpression
import org.jetbrains.uast.UReturnExpression
import org.jetbrains.uast.UPolyadicExpression
import org.jetbrains.uast.USwitchClauseExpressionWithBody
import org.jetbrains.uast.USwitchExpression
import org.jetbrains.uast.UYieldExpression
import org.jetbrains.uast.tryResolveNamed

/**
 * The `KotlinAnalysis` host adapter (design.md §4.5, D12; `docs/implementation-plan.md` Step 4,
 * H5): `UAST/PSI → engine IR`. This is the **only** place in the plugin that converts UAST into
 * [Expr]/[ClassInfo] — everything in `com.genovich.visualide.actions` consumes the IR only, never
 * UAST directly, so the engine is reusable unchanged behind a different host adapter later.
 */
object KotlinAnalysis {
    private const val INVOKE_METHOD_NAME = "invoke"
    private const val DIAGRAM_ANNOTATION_FQN = "com.genovich.components.Diagram"
    private const val CHECKSUM_ATTRIBUTE_NAME = "checksum"

    fun parseClass(uClass: UClass): ClassInfo = ClassInfo(
        name = uClass.name,
        superTypeQualifiedNames = uClass.uastSuperTypes.mapNotNull { it.getQualifiedName() },
        invokeBody = uClass.uastDeclarations
            .findIsInstanceAnd<UMethod> { it.name == INVOKE_METHOD_NAME }
            ?.uastBody
            ?.asSafely<UBlockExpression>()
            ?.expressions
            ?.firstIsInstanceOrNull<UReturnExpression>()
            ?.returnExpression
            ?.let { toExpr(it) },
        diagramChecksum = uClass.findAnnotation(DIAGRAM_ANNOTATION_FQN)
            ?.findAttributeValue(CHECKSUM_ATTRIBUTE_NAME)
            ?.evaluate() as? String,
    )

    /**
     * `UAST → `[FunctionInfo] for a top-level function, e.g. `<Name>Assembly` (design.md §2.8).
     * Kotlin surfaces a top-level function's UAST node as a [UMethod] of a synthetic
     * `<FileName>Kt` facade class, not directly off `UFile` — callers reach [uMethod] via
     * `uFile.classes.first().methods.first()`.
     */
    fun parseFunction(uMethod: UMethod): FunctionInfo = FunctionInfo(
        name = uMethod.name,
        parameters = uMethod.uastParameters.map { parameter ->
            FunctionInfo.Parameter(
                name = parameter.name,
                defaultValue = parameter.uastInitializer?.let { toExpr(it) },
            )
        },
        bodyExpression = uMethod.uastBody
            .asSafely<UBlockExpression>()
            ?.expressions
            ?.firstIsInstanceOrNull<UReturnExpression>()
            ?.returnExpression
            ?.let { toExpr(it) },
    )

    fun toExpr(expression: UExpression): Expr {
        val sourceText = expression.asSourceString()
        val resolved = expression.tryResolveNamed()
        val resolvedName = resolved?.name
        val resolvedQualifiedName = resolved?.kotlinFqName?.asString()

        return when (expression) {
            is UQualifiedReferenceExpression -> QualifiedCall(
                sourceText = sourceText,
                resolvedName = resolvedName,
                resolvedQualifiedName = resolvedQualifiedName,
                receiver = toExpr(expression.receiver),
                selector = toExpr(expression.selector),
            )

            is UCallExpression -> {
                val callee = (expression.sourcePsi as? KtCallExpression)?.let { calleeOf(it) }
                Call(
                    sourceText = sourceText,
                    resolvedName = resolvedName,
                    // UAST resolves a call to its JVM light method, so a top-level function comes
                    // back under its file facade (`kotlin.StandardKt.run`); the IR carries the
                    // Kotlin FQN (`kotlin.run`), as the standalone adapter does.
                    resolvedQualifiedName = callee?.fqName ?: resolvedQualifiedName,
                    methodName = expression.methodName,
                    receiver = expression.receiver?.let { toExpr(it) },
                    arguments = expression.valueArguments.map { toExpr(it) },
                    signature = callee?.signature,
                )
            }

            is ULambdaExpression -> Lambda(
                sourceText = sourceText,
                parameterNames = (expression.sourcePsi as? KtLambdaExpression)
                    ?.valueParameters
                    ?.mapNotNull { it.name }
                    .orEmpty(),
                statements = expression.body
                    .asSafely<UBlockExpression>()
                    ?.expressions
                    ?.map { toStmt(it) }
                    ?: emptyList(),
            )

            is USwitchExpression -> {
                val subject = localVariableOf(expression.expression)
                WhenExpr(
                    sourceText = sourceText,
                    subjectName = subject?.name,
                    subjectInitializer = subject?.uastInitializer?.let { toExpr(it) },
                    cases = expression.body.expressions
                        .filterIsInstance<USwitchClauseExpressionWithBody>()
                        .map { entry ->
                            val caseType = entry.caseValues
                                .singleOrNull()
                                .asSafely<UBinaryExpressionWithType>()
                                ?.typeReference
                                ?.getQualifiedName()
                            WhenCase(
                                sourceText = entry.asSourceString(),
                                caseTypeQualifiedName = caseType,
                                statements = entry.body.expressions.map { toStmt(it) },
                            )
                        },
                )
            }

            // An infix call or an operator has no shape in the IR: left unresolved so no node
            // accepts it. `a to b` resolves to `kotlin.to` and would otherwise read as `Ref("to")`.
            is UPolyadicExpression -> Reference(sourceText = sourceText, resolvedName = null, resolvedQualifiedName = null)

            else -> Reference(
                sourceText = sourceText,
                resolvedName = resolvedName,
                resolvedQualifiedName = resolvedQualifiedName,
            )
        }
    }

    /**
     * Converts one statement of a block body (design.md §2.7's SSA-like normal form: named `val`
     * bindings, then a trailing expression). Total/best-effort like [toExpr] — an unrecognized
     * shape falls back to an [ExprStmt] wrapping the whole statement rather than throwing, so a
     * malformed or hand-written block never aborts the wider conversion.
     *
     * A block's trailing expression is wrapped by UAST — as an implicit [UReturnExpression] for a
     * lambda body, or as a [UYieldExpression] for a `when`-arm body (its equivalent of "this arm's
     * result") — either way unwrapped down to the expression underneath.
     */
    private fun toStmt(expression: UExpression): Stmt {
        val sourceText = expression.asSourceString()
        val local = localVariableOf(expression)
        val initializer = local?.uastInitializer

        return when {
            local != null && initializer != null ->
                ValStmt(sourceText, local.name, toExpr(initializer))

            expression is UReturnExpression ->
                ExprStmt(sourceText, toExpr(expression.returnExpression ?: expression))

            expression is UYieldExpression ->
                ExprStmt(sourceText, toExpr(expression.expression ?: expression))

            else -> ExprStmt(sourceText, toExpr(expression))
        }
    }

    /**
     * The resolved callee's declaration shape (design.md D9), via the Kotlin Analysis API rather
     * than UAST: UAST only exposes the JVM view of a compiled library function (facade class name,
     * `Function0` parameters, an appended `Continuation`, `Object` instead of `Nothing`), which
     * loses exactly the Kotlin-level facts node recognition needs (`inline`, function types,
     * `Nothing`). Null when the call doesn't resolve to a named Kotlin function.
     */
    private fun calleeOf(call: KtCallExpression): Callee = analyze(call) {
        when (val symbol = call.resolveToCall()?.singleFunctionCallOrNull()?.symbol) {
            is KaNamedFunctionSymbol ->
                Callee(symbol.callableId?.asSingleFqName()?.asString(), signatureOf(symbol))
            is KaConstructorSymbol ->
                Callee(symbol.containingClassId?.asFqNameString(), signatureOf(symbol))
            else -> Callee(symbol?.callableId?.asSingleFqName()?.asString(), null)
        }
    }

    /** A call's resolved callee: its Kotlin FQN and, for a named function or constructor, its shape. */
    private class Callee(val fqName: String?, val signature: FunctionSignature?)

    /**
     * Every top-level Kotlin function declared in [scope] (sources and attached library binaries
     * alike), as [FunctionSignature]s — the raw material for
     * [com.genovich.visualide.actions.NodePalette]. Only `inline` single-parameter functions are
     * analyzed (a cheap PSI pre-filter: `inline`, one or two parameters), since nothing else can be a library node kind yet.
     */
    fun discoverTopLevelFunctions(project: Project, scope: GlobalSearchScope): List<FunctionSignature> {
        val index = KotlinTopLevelFunctionFqnNameIndex.Helper
        return StubIndex.getInstance()
            .getAllKeys(index.indexKey, project)
            .asSequence()
            .filterNot { it.startsWith(KOTLIN_STDLIB_PREFIX) }
            .flatMap { fqName -> index[fqName, project, scope] }
            .filter { it.hasModifier(KtTokens.INLINE_KEYWORD) && it.valueParameters.size in 1..2 }
            // `internal`/`private` library functions are public in bytecode; skip them early.
            .filterNot { it.hasModifier(KtTokens.INTERNAL_KEYWORD) || it.hasModifier(KtTokens.PRIVATE_KEYWORD) }
            .mapNotNull { function -> signatureOf(function) }
            .distinct()
            .toList()
    }

    private fun signatureOf(function: KtNamedFunction): FunctionSignature? = analyze(function) {
        (function.symbol as? KaNamedFunctionSymbol)?.let { signatureOf(it) }
    }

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
                FunctionSignature.Parameter(parameter.name.asString(), typeShapeOf(parameter.returnType))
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
                FunctionSignature.Parameter(parameter.name.asString(), typeShapeOf(parameter.returnType))
            },
            returnType = typeShapeOf(symbol.returnType),
            isConstructor = true,
        )
    }

    /**
     * [expandSealed]: for a function type's result, also describe a sealed class's direct cases —
     * that's how a state loop's `step: (S) -> OneOf<S, R>` reveals which case continues and which
     * exits, without the plugin knowing `OneOf`'s name. One level deep only.
     */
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

    private const val KOTLIN_STDLIB_PREFIX = "kotlin."

    private fun KaCallableSymbol.isPublicApi(): Boolean =
        visibility == KaSymbolVisibility.PUBLIC || visibility == KaSymbolVisibility.PROTECTED

    /** `val name = …` as a single-variable [UDeclarationsExpression], if [expression] is one. */
    private fun localVariableOf(expression: UExpression?): ULocalVariable? =
        expression.asSafely<UDeclarationsExpression>()
            ?.declarations
            ?.singleOrNull()
            ?.asSafely<ULocalVariable>()
}
