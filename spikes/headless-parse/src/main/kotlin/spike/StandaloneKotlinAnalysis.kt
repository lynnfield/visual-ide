package spike

import com.genovich.visualide.analysis.Call
import com.genovich.visualide.analysis.ClassInfo
import com.genovich.visualide.analysis.Expr
import com.genovich.visualide.analysis.ExprStmt
import com.genovich.visualide.analysis.FunctionInfo
import com.genovich.visualide.analysis.FunctionSignature
import com.genovich.visualide.analysis.Lambda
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
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.KaImplicitInvokeCall
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPackageSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolLocation
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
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
import org.jetbrains.kotlin.psi.KtWhenConditionIsPattern
import org.jetbrains.kotlin.psi.KtWhenExpression

/**
 * The spike's second host adapter: `Kotlin PSI + standalone Analysis API → engine IR`, the
 * headless twin of the plugin's UAST-based `KotlinAnalysis`. Same IR out, no UAST and no IntelliJ
 * application in.
 *
 * Where UAST's answers are quirky the IR contract depends on them, so this adapter reproduces them
 * (see [resolvedQualifiedNameOfCall]); the M2 split should normalize those instead.
 */
@OptIn(KaExperimentalApi::class)
object StandaloneKotlinAnalysis {
    private val DIAGRAM = ClassId.fromString("com/genovich/components/Diagram")

    fun parseClass(ktClass: KtClassOrObject): ClassInfo = analyze(ktClass) {
        val symbol = ktClass.symbol as? KaNamedClassSymbol
        ClassInfo(
            name = ktClass.name,
            superTypeQualifiedNames = symbol?.superTypes.orEmpty()
                .mapNotNull { (it as? KaClassType)?.classId?.asFqNameString() },
            invokeBody = ktClass.declarations
                .filterIsInstance<KtNamedFunction>()
                .firstOrNull { it.name == "invoke" }
                ?.let { returnedExpression(it) }
                ?.let { toExpr(it) },
            diagramChecksum = symbol?.annotations?.get(DIAGRAM)?.firstOrNull()
                ?.arguments?.firstOrNull { it.name.asString() == "checksum" }
                ?.let { ((it.expression as? KaAnnotationValue.ConstantValue)?.value as? KaConstantValue.StringValue)?.value },
        )
    }

    fun parseFunction(function: KtNamedFunction): FunctionInfo = FunctionInfo(
        name = function.name,
        parameters = function.valueParameters.map { parameter ->
            FunctionInfo.Parameter(parameter.name, parameter.defaultValue?.let { toExpr(it) })
        },
        bodyExpression = returnedExpression(function)?.let { toExpr(it) },
    )

    /** UAST turns `= expr` into `{ return expr }`; both reduce to the returned expression here. */
    private fun returnedExpression(function: KtDeclarationWithBody): KtExpression? =
        when (val body = function.bodyExpression) {
            is KtBlockExpression -> body.statements.filterIsInstance<KtReturnExpression>().firstOrNull()?.returnedExpression
            else -> body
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
                    // UAST resolves a qualified reference to the Kotlin declaration: `kotlin.to`.
                    resolvedQualifiedName = kotlinFqNameOf(resolved),
                    receiver = toExprIn(expression.receiverExpression),
                    selector = selector?.let { toExprIn(it) } ?: Reference(sourceText, null, null),
                )
            }

            is KtCallExpression -> {
                val call = expression.resolveCall()
                val symbol = call?.symbol
                if (normalizeImports && expression.parent !is KtDotQualifiedExpression && isImported(symbol, expression)) {
                    // Experiment: present an imported `f(x)` exactly like the generated `pkg.f(x)`.
                    val fqName = kotlinFqNameOf(symbol)!!
                    val qualifier = fqName.substringBeforeLast('.')
                    QualifiedCall(
                        sourceText = sourceText,
                        resolvedName = nameOf(symbol),
                        resolvedQualifiedName = fqName,
                        receiver = Reference(qualifier, qualifier.substringAfterLast('.'), qualifier),
                        selector = callExpr(expression, call),
                    )
                } else {
                    callExpr(expression, call)
                }
            }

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

            else -> {
                val resolved = resolvedSymbolOf(expression)
                Reference(sourceText, nameOf(resolved), kotlinFqNameOf(resolved))
            }
        }
    }

    private fun KaSession.callExpr(expression: KtCallExpression, call: KaFunctionCall<*>?): Call {
        val symbol = call?.symbol
        val isImplicitInvoke = call is KaImplicitInvokeCall
        return Call(
            sourceText = expression.text,
            resolvedName = nameOf(symbol),
            resolvedQualifiedName = resolvedQualifiedNameOfCall(symbol),
            methodName = if (isImplicitInvoke) "invoke" else expression.calleeExpression?.text?.removeSurrounding("`"),
            // UAST reports `port(x)` as `port.invoke(x)`: the callee is the receiver.
            receiver = if (isImplicitInvoke) expression.calleeExpression?.let { toExprIn(it) } else null,
            arguments = expression.valueArguments.mapNotNull { it.getArgumentExpression() }.map { toExprIn(it) },
            signature = when (symbol) {
                is KaNamedFunctionSymbol -> signatureOf(symbol)
                is KaConstructorSymbol -> signatureOf(symbol)
                else -> null
            },
        )
    }

    /**
     * Off by default (the engine's contract is fully qualified code). On, an unqualified call to a
     * top-level function or a constructor from another package (i.e. one that needed an import),
     * outside the Kotlin stdlib, is reported as if it were written fully qualified: the
     * import-tolerance experiment from the spike write-up.
     */
    var normalizeImports = System.getenv("VISUAL_IDE_NORMALIZE_IMPORTS") == "1"

    private fun isImported(symbol: KaSymbol?, at: KtExpression): Boolean {
        val fqName = kotlinFqNameOf(symbol) ?: return false
        if (fqName.startsWith("kotlin.")) return false
        if (fqName.substringBeforeLast('.') == at.containingKtFile.packageFqName.asString()) return false
        return symbol is KaConstructorSymbol ||
            (symbol is KaNamedFunctionSymbol && symbol.location == KaSymbolLocation.TOP_LEVEL)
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

    /**
     * UAST resolves a *call* to its JVM light method, so a top-level function comes back under its
     * file facade: `kotlin.StandardKt.run`, which `Passing` matches on. Reproduced here so the
     * engine runs unchanged; a host-neutral IR would carry the Kotlin FQN (`kotlin.run`) instead.
     */
    private fun KaSession.resolvedQualifiedNameOfCall(symbol: KaSymbol?): String? = when {
        symbol is KaNamedFunctionSymbol && symbol.location == KaSymbolLocation.TOP_LEVEL ->
            symbol.containingJvmClassName?.let { "$it.${symbol.name.asString()}" } ?: kotlinFqNameOf(symbol)
        else -> kotlinFqNameOf(symbol)
    }

    // ---- Palette discovery: no stub index headless, so walk the library packages' scopes. ----

    fun discoverTopLevelFunctions(anchor: KtElement, packages: Collection<String>): List<FunctionSignature> =
        analyze(anchor) {
            packages
                .filterNot { it == "kotlin" || it.startsWith("kotlin.") }
                .mapNotNull { findPackage(FqName(it)) }
                .flatMap { it.packageScope.callables.filterIsInstance<KaNamedFunctionSymbol>().toList() }
                .filter { it.isInline && it.valueParameters.size in 1..2 }
                .mapNotNull { signatureOf(it) }
                .distinct()
        }

    // ---- Signatures: copied from the plugin's KotlinAnalysis; this half was already Analysis API. ----

    private fun KaSession.signatureOf(symbol: KaNamedFunctionSymbol): FunctionSignature? {
        val fqName = symbol.callableId?.asSingleFqName()?.asString() ?: return null
        return FunctionSignature(
            fqName = fqName,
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
