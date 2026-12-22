package com.genovich.visualide.actions

import com.genovich.visualide.analysis.Call
import com.genovich.visualide.analysis.ClassInfo
import com.genovich.visualide.analysis.DeclaredTypes
import com.genovich.visualide.analysis.FunctionInfo
import com.genovich.visualide.types.TYPE_NOTHING
import java.security.MessageDigest
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

@OptIn(ExperimentalUuidApi::class)
data class ActionDefinition(
    val name: String,
    val body: ActionLayout? = null,
    /**
     * Derived ports (see [signature]) mapped to their assembly-plane default, when they have one
     * other than "required". Attached here, at the definition level, rather than on whichever leaf
     * node happens to produce the port — the body tree stays 100% unaware of T-functions (matches
     * "invisible at the function level"). A port is a T-function exactly when its entry here is
     * [Show] (`portDefaults[portName] == Show`) — see docs/example-rung3.md for why this
     * replaced two earlier designs (a boolean flag on the leaf, then a distinct leaf node type) and
     * a plain `Set<String>` before this.
     */
    val portDefaults: Map<String, PortDefault> = emptyMap(),
    val id: Uuid = Uuid.random(),
    /**
     * Set by [parse] when the source's `@Diagram(checksum = …)` doesn't match the checksum of the
     * parsed-and-regenerated body (design.md §2.4, §4.4) — the body was hand-edited out of band
     * instead of through the diagram tool. `false` for definitions built in memory (nothing to
     * drift from) and always `false` when the source carries no `@Diagram` (a leaf/custom node).
     */
    val isDrifted: Boolean = false,
    /**
     * The types the class declares in its source (set by [parse]), or null for a definition built
     * in memory. [signature] starts from them, so a class written with real types (`Action<Unit,
     * Int>`) keeps them in everything generated from it and in the graph, instead of `T1`…`Tn`.
     */
    val declaredTypes: DeclaredTypes? = null,
) {
    /**
     * Structural type inference (rung 1 / H2), run once and shared by [generate], [generateAssembly],
     * and [generateUiStateFlow]: threads type variables through the body so each port gets its own
     * `Action<in, out>` types instead of a shared placeholder `<Input, Output>`.
     */
    fun signature(observe: ActionLayout.TypeObserver = ActionLayout.TypeObserver.NONE): Signature {
        // Declared types win: ports are seeded with them (a port's first occurrence wins, see
        // Action.inferType), so inference only mints a variable for what the source leaves open.
        val declared = declaredTypes
        val inputType = declared?.inputType ?: INPUT_TYPE
        val ports = LinkedHashMap(declared?.ports.orEmpty())
        val typeParameters = (declared?.typeParameters ?: listOf(INPUT_TYPE)).toMutableList()
        var next = 1
        val fresh = {
            generateSequence { "T${next++}" }.first { it !in typeParameters }.also(typeParameters::add)
        }
        // Seeded with the composite's own input so a top-level Ref(INPUT_PARAM_NAME) resolves to
        // a real type (design.md §2.5) — see ActionLayout.inferType's `scope` parameter.
        val scope = mutableMapOf(INPUT_PARAM_NAME to inputType)
        val inferredOutput = body?.inferType(inputType, fresh, ports, scope, observe) ?: TYPE_NOTHING
        val outputType = declared?.outputType ?: inferredOutput
        if (declared == null) return Signature(typeParameters, ports, outputType, inputType)
        // A variable minted inside the body (a property read's type, see [Project]) that no port, input
        // or output mentions isn't a parameter of the class: the class as written doesn't declare it.
        val used = identifiersIn(ports.values.flatMap { listOf(it.first, it.second) } + inputType + outputType)
        return Signature(typeParameters.filter { it in declared.typeParameters || it in used }, ports, outputType, inputType)
    }

    @OptIn(ExperimentalUuidApi::class)
    fun generate(): String {
        val signature = signature()
        val typeParameters = signature.typeParameters.angled()

        val portDeclarations =
            if (signature.ports.isEmpty()) {
                ""
            } else {
                signature.ports.entries.joinToString(
                    separator = ",\n",
                    prefix = "\n"
                ) { (portName, io) ->
                    "val `$portName`: $COM_GENOVICH_COMPONENTS_ACTION<${io.first}, ${io.second}>"
                }
            }

        val inputParamName = INPUT_PARAM_NAME
        val bodyCode = bodyCode(inputParamName)
        return """
            @$COM_GENOVICH_COMPONENTS_NODE
            @$COM_GENOVICH_COMPONENTS_DIAGRAM(version = 1, checksum = "${checksumOf(bodyCode)}")
            class `${name}`$typeParameters($portDeclarations) : $COM_GENOVICH_COMPONENTS_ACTION<${signature.inputType}, ${signature.outputType}>() {
                override suspend operator fun $INVOKE_METHOD_NAME($inputParamName: ${signature.inputType}): ${signature.outputType} =
                    $bodyCode
            }
        """.trimIndent()
    }

    /** The normalized body text (design.md §2.7) the [checksumOf] hash is taken over. */
    private fun bodyCode(inputParamName: String): String =
        body?.generate(inputParamName) ?: TodoStub.generate()

    /**
     * The dependency-plane factory (design.md §3.2): a function taking every leaf port as a
     * parameter and constructing this definition's class. A port whose [portDefaults] entry is
     * [Show] gets a `Show(flow)` default instead of a required parameter, sourced from a
     * [generateUiStateFlow] instance threaded in as this function's own defaulted *first* parameter
     * (a Kotlin default expression can only reference earlier parameters, never a body-local `val`
     * — and the class can't be a singleton `object` since ports are still abstract type variables
     * at this rung), which also gives it a D5 override seam for free.
     */
    fun generateAssembly(): String {
        val signature = signature()
        val typeParameters = signature.typeParameters.angled()
        val parameterLines = assemblyParameters(signature)
        val constructorArguments = signature.ports.keys.map { portName -> "`$portName` = `$portName`" }

        // Built line by line rather than from a trimIndent()ed template: the interpolated lists span
        // several lines, which would leave the file unindented (the IDE plugin reformatted it, the
        // headless engine writes it as it is).
        return buildString {
            append("fun ${if (typeParameters.isEmpty()) "" else "$typeParameters "}`${name}$ASSEMBLY_SUFFIX`(")
            appendArgumentLines(parameterLines, indent = "    ")
            append("): `${name}`$typeParameters =\n")
            append("    `${name}`(")
            appendArgumentLines(constructorArguments, indent = "        ")
            append(if (constructorArguments.isEmpty()) ")" else "    )")
        }
    }

    /**
     * The `<Name>Assembly` function's parameters, one declaration each (`uiStateFlow` first when
     * there are T-functions, then every port, `Show`-defaulted or required): what anything that
     * wraps the assembly (the M5 recorder) declares too.
     */
    fun assemblyParameters(signature: Signature = signature()): List<String> {
        val tFunctionPortNames = signature.ports.keys.filter { portDefaults[it] == Show }
        val uiStateFlowName = "${name}$UI_STATE_FLOW_SUFFIX"
        return buildList {
            if (tFunctionPortNames.isNotEmpty()) {
                val uiStateFlowTypeParameters =
                    uiStateFlowTypeParameters(signature, tFunctionPortNames)
                add("`$UI_STATE_FLOW_PARAM_NAME`: `$uiStateFlowName`${uiStateFlowTypeParameters.angled()} = `$uiStateFlowName`()")
            }
            signature.ports.forEach { (portName, io) ->
                val default = if (portDefaults[portName] == Show) {
                    " = ${Show.SHOW_FQN}(`$UI_STATE_FLOW_PARAM_NAME`.`$portName$FLOW_SUFFIX`)"
                } else {
                    ""
                }
                add("`$portName`: $COM_GENOVICH_COMPONENTS_ACTION<${io.first}, ${io.second}>$default")
            }
        }
    }

    /** `\n` + one [indent]ed line per argument, each ending in a comma, or nothing when [arguments] is empty. */
    private fun StringBuilder.appendArgumentLines(arguments: List<String>, indent: String) {
        if (arguments.isEmpty()) return
        append('\n')
        arguments.forEach { append(indent).append(it).append(",\n") }
    }

    /**
     * The state projection (design.md §3.3): a class mirroring the T-function ports (those whose
     * [portDefaults] entry is [Show]), one `MutableStateFlow<UiState<in, out>?>` per port,
     * `combine`d into a sealed "which screen is live" `Screen` (one case per T-function). `null`
     * when there are no T-function ports — nothing to project, so no file is generated (see
     * [com.genovich.visualide.toolWindow]'s `save()`, which skips writing the third file in that
     * case).
     */
    fun generateUiStateFlow(): String? {
        val signature = signature()
        val tFunctionPortNames = signature.ports.keys.filter { portDefaults[it] == Show }
        if (tFunctionPortNames.isEmpty()) return null

        val typeParameters = uiStateFlowTypeParameters(signature, tFunctionPortNames).angled()

        // Line by line, for the same reason as generateAssembly: a trimIndent()ed template with
        // multi-line interpolations comes out unindented.
        return buildString {
            append("class `${name}$UI_STATE_FLOW_SUFFIX`$typeParameters {\n")
            tFunctionPortNames.forEach { portName ->
                val (inputType, outputType) = signature.ports.getValue(portName)
                append("    val `$portName$FLOW_SUFFIX`: $MUTABLE_STATE_FLOW_FQN<$COM_GENOVICH_COMPONENTS_UI_STATE<$inputType, $outputType>?> =\n")
                append("        $MUTABLE_STATE_FLOW_FQN(null)\n")
                append('\n')
            }
            // Screen is nested for readability, but Kotlin's nested (non-inner; sealed interfaces
            // can't be `inner`) types don't inherit the enclosing class's type parameters — it must
            // redeclare its own, matching the outer class's list so callers pass the same types.
            append("    sealed interface Screen$typeParameters {\n")
            tFunctionPortNames.forEach { portName ->
                val (inputType, outputType) = signature.ports.getValue(portName)
                append("        data class `${screenCaseName(portName)}`$typeParameters(val state: $STATE_FLOW_FQN<$COM_GENOVICH_COMPONENTS_UI_STATE<$inputType, $outputType>>) : Screen$typeParameters\n")
            }
            append("    }\n")
            append('\n')
            append("    val screen: $STATE_FLOW_FQN<Screen$typeParameters?> =\n")
            append("        $COM_GENOVICH_COMPONENTS_COMBINE(\n")
            append(
                tFunctionPortNames.joinToString(separator = ",\n", postfix = "\n") { portName ->
                    "            $COM_GENOVICH_COMPONENTS_EMIT_SELF_WHEN_HAVE_VALUE(`$portName$FLOW_SUFFIX`) { Screen.`${screenCaseName(portName)}`(it) }"
                },
            )
            append("        ) { cases -> cases.firstOrNull { it != null } }\n")
            append("}")
        }
    }

    /** Type parameters (in [Signature.typeParameters] order) referenced by [tFunctionPortNames]. */
    private fun uiStateFlowTypeParameters(
        signature: Signature,
        tFunctionPortNames: Collection<String>,
    ): List<String> {
        val used = identifiersIn(tFunctionPortNames.flatMap { signature.ports.getValue(it).toList() })
        return signature.typeParameters.filter { it in used }
    }

    /**
     * The type names used in [types]. A type parameter is used when it appears as a name of its own,
     * also nested (`kotlin.Pair<Input, T1>`): an identifier not preceded by `.` (so `kotlin.Int`
     * doesn't make `Int` a use).
     */
    private fun identifiersIn(types: List<String>): Set<String> =
        types.flatMapTo(mutableSetOf()) { type -> TYPE_NAME.findAll(type).map { it.value } }

    /** `<A, B>`, or nothing for a class or function without type parameters. */
    private fun List<String>.angled(): String =
        if (isEmpty()) "" else joinToString(separator = ", ", prefix = "<", postfix = ">")

    private fun screenCaseName(portName: String): String =
        portName.replaceFirstChar(Char::uppercaseChar)

    /**
     * [typeParameters] in declaration order (`Input, T1..Tn`, or the class's own); [ports] in the
     * class's constructor order when it declares them, first-use order otherwise.
     */
    data class Signature(
        val typeParameters: List<String>,
        val ports: Map<String, Pair<String, String>>,
        val outputType: String,
        val inputType: String = INPUT_TYPE,
    )

    /**
     * A port's assembly-plane default value (design.md §3.2 point 1, "Wiring"). [Show] is the only
     * implementation today — see its KDoc — but this is a closed set a future binding kind (e.g.
     * wiring a port to a child `*Assembly(...)` call) would extend, rather than a bespoke
     * boolean/name-set concept per binding kind.
     */
    sealed interface PortDefault

    companion object {
        const val INVOKE_METHOD_NAME = "invoke"
        const val COM_GENOVICH_COMPONENTS_ACTION = "com.genovich.components.Action"
        /** `Action`'s own parent, the interface: a class extending it directly is as much a flow. */
        const val COM_GENOVICH_COMPONENTS_ACTION_BASE = "com.genovich.components.ActionBase"
        // kotlinx.coroutines' flows, as the real components library uses (not its own types)
        const val MUTABLE_STATE_FLOW_FQN =
            "kotlinx.coroutines.flow.MutableStateFlow"
        const val STATE_FLOW_FQN = "kotlinx.coroutines.flow.StateFlow"
        const val COM_GENOVICH_COMPONENTS_UI_STATE = "com.genovich.components.UiState"
        const val COM_GENOVICH_COMPONENTS_COMBINE = "com.genovich.components.combine"
        const val COM_GENOVICH_COMPONENTS_EMIT_SELF_WHEN_HAVE_VALUE =
            "com.genovich.components.emitSelfWhenHaveValue"
        const val COM_GENOVICH_COMPONENTS_NODE = "com.genovich.components.Node"
        const val COM_GENOVICH_COMPONENTS_DIAGRAM = "com.genovich.components.Diagram"
        const val INPUT_TYPE = "Input"
        const val INPUT_PARAM_NAME = "input"
        const val ASSEMBLY_SUFFIX = "Assembly"
        const val UI_STATE_FLOW_SUFFIX = "UiStateFlow"
        const val UI_STATE_FLOW_PARAM_NAME = "uiStateFlow"
        const val FLOW_SUFFIX = "Flow"
        private val TYPE_NAME = Regex("""(?<![\w.])[A-Za-z_]\w*""")

        /**
         * Consumes [ClassInfo] — the engine IR (design.md §4.5, D12) — never UAST/PSI directly;
         * [com.genovich.visualide.analysis.KotlinAnalysis] is the sole adapter that builds one from
         * a UAST `UClass`. Callers (the tool window, tests) convert first.
         */
        fun parse(classInfo: ClassInfo): ActionDefinition? =
            classInfo
                .takeIf {
                    COM_GENOVICH_COMPONENTS_ACTION in it.superTypeQualifiedNames ||
                        COM_GENOVICH_COMPONENTS_ACTION_BASE in it.superTypeQualifiedNames
                }
                ?.let {
                    val definition = ActionDefinition(
                        name = it.name ?: "Unknown",
                        // A body that doesn't parse leaves the definition empty rather than failing
                        // it; ActionLayout.parse on the same body gives the reason.
                        body = it.invokeBody
                            ?.let { expr -> ActionLayout.parse(expr) }
                            ?.getOrNull()
                            ?.flowing(INPUT_PARAM_NAME),
                        declaredTypes = it.declaredTypes,
                    )
                    val storedChecksum = it.diagramChecksum
                    if (storedChecksum == null) {
                        definition
                    } else {
                        definition.copy(
                            isDrifted = storedChecksum != checksumOf(definition.bodyCode(INPUT_PARAM_NAME)),
                        )
                    }
                }

        /**
         * Recovers [portDefaults] from [definition]'s already-parsed `<Name>Assembly.kt`
         * (design.md §2.8, the dependency-plane round-trip) — the only place T-function attachment
         * survives once a project is reopened, since the function file's body tree stays 100%
         * unaware of T-functions (see [portDefaults]'s KDoc). Mirrors exactly what
         * [generateAssembly] emits today — a required parameter vs. one defaulted to
         * `Show(uiStateFlow.<port>Flow)` — not the fuller dependency-plane grammar (child-assembly
         * wiring, decorators, shared singletons) design.md §2.8 describes, since [generateAssembly]
         * doesn't produce those yet either (`docs/example-rung2.md`'s "Limitations").
         *
         * Returns null if [functionInfo] doesn't look like [definition]'s own assembly (wrong
         * name, or a body that isn't a call constructing [definition]'s own class) — best-effort,
         * matching every other parser in this package. A parameter whose name isn't one of
         * [definition]'s ports (e.g. `uiStateFlow` itself) is silently skipped rather than failing
         * the whole parse.
         */
        fun parseAssembly(functionInfo: FunctionInfo, definition: ActionDefinition): ActionDefinition? {
            if (functionInfo.name != "${definition.name}$ASSEMBLY_SUFFIX") return null
            val body = functionInfo.bodyExpression as? Call ?: return null
            if (body.resolvedName != definition.name) return null

            val ports = definition.signature().ports.keys
            val recoveredDefaults = functionInfo.parameters
                .mapNotNull { parameter ->
                    val portName = parameter.name?.takeIf { it in ports } ?: return@mapNotNull null
                    val default = parameter.defaultValue ?: return@mapNotNull null
                    Show.parse(default).getOrNull()?.let { portName to Show }
                }
                .toMap()

            return definition.copy(portDefaults = recoveredDefaults)
        }

        /**
         * T-functions from wiring written by hand: a function named like the class whose parameter for
         * a port pairs it with a `StateFlow<UiState<…>?>` ([FunctionInfo.Parameter.isShownPair]). The
         * type says it all, so the function's body isn't read. A pair with any other state is a child
         * flow with screens of its own, not a T-function. Null when no port is paired that way.
         */
        fun parsePairedWiring(functionInfo: FunctionInfo, definition: ActionDefinition): ActionDefinition? {
            if (functionInfo.name != definition.name) return null
            val ports = definition.signature().ports.keys
            val shown = functionInfo.parameters.filter { it.isShownPair }.mapNotNull { it.name }.filter { it in ports }
            return if (shown.isEmpty()) null else definition.copy(portDefaults = shown.associateWith { Show })
        }

        /** SHA-256 of [bodyCode], the checksum stored in `@Diagram` and checked for drift on [parse]. */
        private fun checksumOf(bodyCode: String): String {
            val digest =
                MessageDigest.getInstance("SHA-256").digest(bodyCode.toByteArray(Charsets.UTF_8))
            return "sha256:" + digest.joinToString(separator = "") { "%02x".format(it) }
        }
    }
}
