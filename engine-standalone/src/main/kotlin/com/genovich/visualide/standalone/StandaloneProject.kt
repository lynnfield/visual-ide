// The context-parameter `session.analyze` endpoint replacing it is new in 2.5; this keeps the
// same KaSession-receiver style as the plugin's KotlinAnalysis.
@file:Suppress("DEPRECATION")

package com.genovich.visualide.standalone

import com.genovich.visualide.actions.ActionDefinition
import com.genovich.visualide.actions.ActionLayout
import com.genovich.visualide.actions.NodePalette
import com.genovich.visualide.actions.Show
import com.genovich.visualide.graph.FlowGraph
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.components.KaDiagnosticCheckerFilter
import org.jetbrains.kotlin.analysis.api.diagnostics.KaSeverity
import org.jetbrains.kotlin.analysis.api.standalone.buildStandaloneAnalysisAPISession
import org.jetbrains.kotlin.analysis.project.structure.builder.buildKtLibraryModule
import org.jetbrains.kotlin.analysis.project.structure.builder.buildKtSdkModule
import org.jetbrains.kotlin.analysis.project.structure.builder.buildKtSourceModule
import org.jetbrains.kotlin.config.ApiVersion
import org.jetbrains.kotlin.config.JvmTarget
import org.jetbrains.kotlin.config.LanguageFeature
import org.jetbrains.kotlin.config.LanguageVersion
import org.jetbrains.kotlin.config.LanguageVersionSettingsImpl
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtPsiFactory
import java.io.File
import java.nio.file.Path
import java.util.zip.ZipFile
import kotlin.io.path.Path

/**
 * A Kotlin project opened headless: a standalone Analysis API session over its sources and compile
 * classpath (plus the running JDK), and the engine's operations on it — parse every `Action` class
 * into its diagram model, recover T-function ports from the `*Assembly` functions, infer the node
 * palette from the classpath, and list the compiler's own errors.
 *
 * The session snapshots the files when it's opened; reopen to see edits. Close it when done (it
 * owns an IntelliJ core application's disposable).
 */
class StandaloneProject private constructor(
    private val disposable: Disposable,
    /** Every Kotlin source file, in path order. */
    val files: List<KtFile>,
    private val classpath: List<Path>,
    /** Multiplatform modules' JVM test source folders ([GradleClasspath.testRoots]). */
    val testRoots: List<Path>,
    private val ideaProject: Project,
    private val wiringRoots: List<Path>,
) : AutoCloseable {

    /** One `Action` class, parsed. */
    data class Definition(
        val file: KtFile,
        /** The model, its T-function ports recovered from how the class is wired ([definitions]). */
        val definition: ActionDefinition,
        /** Why the `invoke` body didn't parse; null when it did (or there's no body). */
        val bodyError: Throwable?,
        /** The class itself, for anchoring problems to lines ([Checker]). */
        val declaration: KtClassOrObject,
        /**
         * A leaf: an `Action` with no ports, whose body is plain Kotlin over a platform
         * object (`store.toggle(input)`, `call.await()`). It is a port's implementation, not a flow,
         * so its body isn't parsed: [bodyError] is null and [definition] has no body.
         */
        val leaf: Boolean = false,
    )

    /**
     * Every class extending `com.genovich.components.Action` or its parent `ActionBase`, parsed
     * (design.md §2.7's grammar). A port is a T-function when its `<Name>Assembly` or its wiring
     * function's types say so, or when the app hands it a `Show` ([WiringReader]). Types alone can take a
     * flow whose own UI state is one `UiState` for a T-function; the app handing it that flow settles it.
     */
    fun definitions(): List<Definition> = definitions

    private val definitions by lazy {
        parsed.map { found ->
            val name = found.definition.name
            val shown = wiring.shown[name].orEmpty()
            val running = wiring.running[name].orEmpty()
            val known = found.definition.portDefaults
            if (shown.isEmpty() && known.keys.none { it in running }) return@map found
            val defaults = found.definition.signature().ports.keys.mapNotNull { port ->
                when (port) {
                    in shown -> port to (known[port] ?: Show)
                    in running -> null
                    else -> known[port]?.let { port to it }
                }
            }
            found.copy(definition = found.definition.copy(portDefaults = defaults.toMap()))
        }
    }

    /** [definitions], as their own declarations have them: before the wiring is read. */
    private val parsed: List<Definition> by lazy {
        val functions = files.flatMap { file -> file.declarations.filterIsInstance<KtNamedFunction>() }
        val assemblies = functions
            .filter { it.name.orEmpty().endsWith(ActionDefinition.ASSEMBLY_SUFFIX) }
        files.flatMap { file ->
            file.declarations.filterIsInstance<KtClassOrObject>().mapNotNull { ktClass ->
                if (ktClass is KtClass && ktClass.isInterface()) return@mapNotNull null // a port's type, not a flow
                val info = StandaloneKotlinAnalysis.parseClass(ktClass)
                val parsed = ActionDefinition.parse(info) ?: return@mapNotNull null
                if (info.declaredTypes?.ports?.isEmpty() == true) {
                    return@mapNotNull Definition(file, parsed.copy(body = null), null, ktClass, leaf = true)
                }
                val bodyError = info.invokeBody?.let { ActionLayout.parse(it).exceptionOrNull() }
                val withPorts = assemblies
                    .filter { it.containingKtFile.packageFqName == file.packageFqName }
                    .firstNotNullOfOrNull { assembly ->
                        ActionDefinition.parseAssembly(StandaloneKotlinAnalysis.parseFunction(assembly), parsed)
                    }
                    ?: functions
                        .filter { it.name == parsed.name && it.containingKtFile.packageFqName == file.packageFqName }
                        .firstNotNullOfOrNull { ActionDefinition.parsePairedWiring(StandaloneKotlinAnalysis.parseFunction(it), parsed) }
                Definition(file, withPorts ?: parsed, bodyError, ktClass)
            }
        }
    }

    /**
     * Which flow each port of the [definitions] runs, read from the code that wires them ([WiringReader]):
     * [files], and the source folders of targets the engine can't open ([GradleClasspath.wiringRoots]),
     * whose syntax is enough. [pathOf] names a file in the result.
     */
    fun wiring(pathOf: (Path) -> String): List<FlowGraph.WiredFlow> = wiring.flows.map { it.copy(file = pathOf(Path(it.file))) }

    private val wiring by lazy {
        val factory = KtPsiFactory(ideaProject, markGenerated = false)
        val paths = files.associateWithTo(LinkedHashMap()) { Path(it.virtualFilePath) }
        wiringRoots.flatMap { root -> root.toFile().walkTopDown().filter { it.isFile && it.extension == "kt" }.sortedBy { it.path } }
            .distinct()
            .forEach { paths[factory.createFile(it.name, it.readText().replace("\r\n", "\n"))] = it.toPath() }
        val flows = parsed.associate { found ->
            found.definition.name to WiringReader.Flow(found.declaration, if (found.leaf) emptySet() else found.definition.signature().ports.keys)
        }
        WiringReader(flows, paths.keys.toList()) { paths.getValue(it).toString() }.read()
    }

    /** The node kinds the classpath's libraries offer (design.md D9), inferred from their signatures. */
    fun palette(): NodePalette {
        val anchor = files.firstOrNull() ?: return NodePalette.Empty
        return NodePalette.of(StandaloneKotlinAnalysis.discoverTopLevelFunctions(anchor, packagesOf(classpath)))
    }

    /** The compiler's errors in [file], one line each: what `check` reports when an edit doesn't type-check. */
    fun compilerErrors(file: KtFile): List<String> =
        compilerDiagnostics(file).map { "${it.factoryName}: ${it.message}" }

    /** One compiler error, anchored at its first text range. */
    data class Diagnostic(val factoryName: String, val message: String, val offset: Int)

    /** The compiler's errors in [file], with where they start. */
    fun compilerDiagnostics(file: KtFile): List<Diagnostic> = analyze(file) {
        file.collectDiagnostics(KaDiagnosticCheckerFilter.ONLY_COMMON_CHECKERS)
            .filter { it.severity == KaSeverity.ERROR }
            .map { diagnostic ->
                Diagnostic(
                    factoryName = diagnostic.factoryName,
                    message = diagnostic.defaultMessage.lineSequence().first(),
                    offset = diagnostic.textRanges.firstOrNull()?.startOffset ?: diagnostic.psi.textOffset,
                )
            }
            .sortedBy { it.offset }
    }

    override fun close() = Disposer.dispose(disposable)

    companion object {
        /**
         * Opens [sourceRoots] (directories or single files) against [classpath], compiled for [jvmTarget].
         * [commonSourceRoots], those of them shared between a Multiplatform module's targets, are a
         * module of their own that the rest refines, as the Kotlin compiler has it: an `expect` and its
         * `actual` in one module is an error. They are still compiled for the JVM, against the JVM jars.
         */
        fun open(
            sourceRoots: List<Path>,
            classpath: List<Path>,
            jvmTarget: String? = null,
            commonSourceRoots: List<Path> = emptyList(),
            testRoots: List<Path> = emptyList(),
            wiringRoots: List<Path> = emptyList(),
        ): StandaloneProject {
            // Inlining a library built for a newer JVM target than the default (1.8) is an error.
            val platform = jvmTarget?.let { JvmTarget.fromString(it) }
                ?.let { JvmPlatforms.jvmPlatformByTargetVersion(it) }
                ?: JvmPlatforms.defaultJvmPlatform
            val disposable = Disposer.newDisposable("visual-ide-engine")
            try {
                val session = buildStandaloneAnalysisAPISession(disposable) {
                    registerSerializationPlugin()
                    buildKtModuleProvider {
                        this.platform = platform
                        val jdk = addModule(buildKtSdkModule {
                            addBinaryRootsFromJdkHome(Path(System.getProperty("java.home")), isJre = true)
                            this.platform = platform
                            libraryName = "JDK"
                        })
                        val libraries = addModule(buildKtLibraryModule {
                            addBinaryRoots(classpath)
                            this.platform = platform
                            libraryName = "compileClasspath"
                        })
                        val common = commonSourceRoots.takeIf { it.isNotEmpty() }?.let { roots ->
                            addModule(buildKtSourceModule {
                                addSourceRoots(roots)
                                addRegularDependency(libraries)
                                addRegularDependency(jdk)
                                this.platform = platform
                                languageVersionSettings = MULTIPLATFORM
                                moduleName = "common"
                            })
                        }
                        addModule(buildKtSourceModule {
                            addSourceRoots(sourceRoots - commonSourceRoots.toSet())
                            addRegularDependency(libraries)
                            addRegularDependency(jdk)
                            if (common != null) {
                                addDependsOnDependency(common)
                                languageVersionSettings = MULTIPLATFORM
                            }
                            this.platform = platform
                            moduleName = "main"
                        })
                    }
                }
                val files = session.modulesWithFiles.values.flatten()
                    .filterIsInstance<KtFile>()
                    .sortedBy { it.virtualFilePath }
                return StandaloneProject(disposable, files, classpath, testRoots, session.project, wiringRoots)
            } catch (t: Throwable) {
                Disposer.dispose(disposable)
                throw t
            }
        }

        /** Opens a Gradle project: its classpath, source roots and JVM target come from Gradle. */
        fun openGradle(projectDir: File, extraSourceRoots: List<Path> = emptyList()): StandaloneProject =
            open(GradleClasspath.read(projectDir), extraSourceRoots)

        /** Opens a project whose Gradle model was already read (and maybe cached: [ClasspathCache]). */
        fun open(gradle: GradleClasspath, extraSourceRoots: List<Path> = emptyList()): StandaloneProject =
            open(gradle.sourceRoots + extraSourceRoots, gradle.classpath, gradle.jvmTarget, gradle.commonSourceRoots, gradle.testRoots, gradle.wiringRoots)

        private val MULTIPLATFORM = LanguageVersionSettingsImpl(
            LanguageVersion.LATEST_STABLE,
            ApiVersion.LATEST_STABLE,
            specificFeatures = mapOf(LanguageFeature.MultiPlatformProjects to LanguageFeature.State.ENABLED),
        )

        /** Packages holding classes in the [classpath] jars: the headless stand-in for IntelliJ's stub index. */
        private fun packagesOf(classpath: List<Path>): Set<String> = classpath
            .map { it.toFile() }
            .filter { it.isFile && it.extension == "jar" }
            .flatMapTo(sortedSetOf()) { jar ->
                ZipFile(jar).use { zip ->
                    zip.entries().asSequence()
                        .map { it.name }
                        .filter { it.endsWith(".class") && !it.startsWith("META-INF") && '/' in it }
                        .map { it.substringBeforeLast('/').replace('/', '.') }
                        .toSet()
                }
            }
    }
}

/** What a leaf's flow shows instead of a body ([StandaloneProject.Definition.leaf]). */
const val LEAF_NOTE = "a leaf: no ports, its body is plain Kotlin over a platform object"
