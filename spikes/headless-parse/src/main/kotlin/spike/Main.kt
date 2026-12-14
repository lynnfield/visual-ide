package spike

import com.genovich.visualide.actions.ActionDefinition
import com.genovich.visualide.actions.ActionLayout
import com.genovich.visualide.actions.NodePalette
import com.intellij.openapi.util.Disposer
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.components.KaDiagnosticCheckerFilter
import org.jetbrains.kotlin.analysis.api.diagnostics.KaSeverity
import kotlin.system.exitProcess
import org.jetbrains.kotlin.analysis.api.standalone.buildStandaloneAnalysisAPISession
import org.jetbrains.kotlin.analysis.project.structure.builder.buildKtLibraryModule
import org.jetbrains.kotlin.analysis.project.structure.builder.buildKtSdkModule
import org.jetbrains.kotlin.analysis.project.structure.builder.buildKtSourceModule
import org.jetbrains.kotlin.config.JvmTarget
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import java.io.File
import java.nio.file.Path
import java.nio.file.Paths
import java.util.zip.ZipFile
import kotlin.io.path.Path
import kotlin.time.measureTimedValue

/**
 * Headless parse spike. Usage:
 *
 *     run --args="<gradle project dir> [extra source root …]"
 *
 * Reads the project's compile classpath and source roots from Gradle (an init script, so the
 * project's own build stays untouched), opens a standalone Analysis API session over them, and
 * feeds every class and `*Assembly` function to the plugin's engine, unchanged.
 */
fun main(args: Array<String>) {
    try {
        run(args)
    } catch (t: Throwable) {
        t.printStackTrace()
    } finally {
        // The standalone IntelliJ application leaves non-daemon pool threads behind.
        exitProcess(0)
    }
}

private fun run(args: Array<String>) {
    val projectDir = File(args.getOrNull(0) ?: error("usage: <gradle project dir> [extra source root …]")).canonicalFile
    val extraSources = args.drop(1).map { Paths.get(it).toAbsolutePath() }

    val (gradle, gradleTime) = measureTimedValue { GradleClasspath.read(projectDir) }
    println("== Gradle: ${gradle.classpath.size} classpath entries, ${gradle.sourceRoots.size} source roots ($gradleTime)")
    gradle.classpath.forEach { println("   cp  ${it.fileName}") }
    (gradle.sourceRoots + extraSources).forEach { println("   src $it") }

    val jvmPlatform = gradle.jvmTarget?.let { JvmTarget.fromString(it) }
        ?.let { JvmPlatforms.jvmPlatformByTargetVersion(it) }
        ?: JvmPlatforms.defaultJvmPlatform
    println("   jvmTarget ${gradle.jvmTarget}")

    val disposable = Disposer.newDisposable("headless-parse-spike")
    try {
        val (session, sessionTime) = measureTimedValue {
            buildStandaloneAnalysisAPISession(disposable) {
                buildKtModuleProvider {
                    platform = jvmPlatform
                    val jdk = addModule(buildKtSdkModule {
                        addBinaryRootsFromJdkHome(Path(System.getProperty("java.home")), isJre = true)
                        platform = jvmPlatform
                        libraryName = "JDK"
                    })
                    val classpath = addModule(buildKtLibraryModule {
                        addBinaryRoots(gradle.classpath)
                        platform = jvmPlatform
                        libraryName = "compileClasspath"
                    })
                    addModule(buildKtSourceModule {
                        addSourceRoots(gradle.sourceRoots + extraSources)
                        addRegularDependency(classpath)
                        addRegularDependency(jdk)
                        platform = jvmPlatform
                        moduleName = "main"
                    })
                }
            }
        }
        println("== Standalone session built ($sessionTime)")

        val files = session.modulesWithFiles.values.flatten().filterIsInstance<KtFile>().sortedBy { it.virtualFilePath }
        println("== ${files.size} Kotlin files")

        report(files, gradle)
    } finally {
        Disposer.dispose(disposable)
    }
}

private fun report(files: List<KtFile>, gradle: GradleClasspath) {
        // Does standalone resolve what the IDE resolves? The compiler's own errors, per file.
        for (file in files) {
            val errors = analyze(file) {
                file.collectDiagnostics(KaDiagnosticCheckerFilter.ONLY_COMMON_CHECKERS)
                    .filter { it.severity == KaSeverity.ERROR }
                    .map { "${it.factoryName}: ${it.defaultMessage.lineSequence().first().take(140)}" }
            }
            println("-- ${file.name}: ${errors.size} compiler errors" + errors.joinToString("") { "\n     $it" })
        }

        val definitions = mutableMapOf<String, ActionDefinition>()
        for (file in files) {
            for (ktClass in file.declarations.filterIsInstance<KtClassOrObject>()) {
                val (info, time) = measureTimedValue { StandaloneKotlinAnalysis.parseClass(ktClass) }
                if ("com.genovich.components.Action" !in info.superTypeQualifiedNames) continue
                println("\n-- class ${info.name} (${file.name}, IR in $time)")
                // ActionDefinition.parse swallows a body failure into body = null; parse the body
                // directly too, to show why.
                val body = info.invokeBody?.let { ActionLayout.parse(it) }
                body?.exceptionOrNull()?.let { println("   body FAILED:\n" + describe(it, "     ")) }
                val definition = ActionDefinition.parse(info) ?: continue
                definitions[definition.name.value] = definition
                if (body?.isSuccess == true) {
                    println("   body: " + shape(definition.body.value))
                    println("   ports: " + definition.signature().ports)
                    println("   drifted: ${definition.isDrifted}  (checksum ${if (info.diagramChecksum == null) "absent" else "present"})")
                    val regenerated = "package ${file.packageFqName.asString()}\n\n${definition.generate()}\n"
                    println("   regenerate == file on disk: ${regenerated == file.text}")
                }
            }
        }

        for (file in files) {
            for (function in file.declarations.filterIsInstance<KtNamedFunction>()) {
                val name = function.name ?: continue
                val definition = definitions[name.removeSuffix("Assembly")] ?: continue
                val recovered = ActionDefinition.parseAssembly(StandaloneKotlinAnalysis.parseFunction(function), definition)
                println("\n-- assembly $name: T-function ports = ${recovered?.portDefaults?.value?.keys ?: "NOT RECOGNIZED"}")
            }
        }

        val anchor = files.firstOrNull() ?: return
        val (palette, paletteTime) = measureTimedValue {
            NodePalette.of(StandaloneKotlinAnalysis.discoverTopLevelFunctions(anchor, packagesOf(gradle.classpath)))
        }
        println("\n== Palette from the classpath ($paletteTime)")
        palette.scopeKinds.forEach { println("   scope ${it.fqName} returns=${it.returns}") }
        palette.loopKinds.forEach { println("   loop  ${it.fqName} again=${it.again.fqName} exit=${it.exit.fqName}") }
}

/** Packages that hold `.class` files in [jars]: the headless stand-in for IntelliJ's stub index. */
private fun packagesOf(jars: List<Path>): Set<String> = jars
    .filter { it.toString().endsWith(".jar") }
    .flatMap { jar ->
        ZipFile(jar.toFile()).use { zip ->
            zip.entries().asSequence()
                .map { it.name }
                .filter { it.endsWith(".class") && !it.startsWith("META-INF") && '/' in it }
                .map { it.substringBeforeLast('/').replace('/', '.') }
                .toSet()
        }
    }
    .toSet()

/** ActionLayout iterates its whole subtree, pre-order: good enough to eyeball the shape. */
private fun shape(layout: ActionLayout?): String = layout?.joinToString(" > ") { it::class.simpleName.orEmpty() } ?: "∅"

/** The engine's failures are a tree (each parser's reason is a suppressed exception): flatten it. */
private fun describe(t: Throwable, indent: String, depth: Int = 0): String = buildString {
    if (depth > 8) return@buildString
    append(indent).append(t.message?.lineSequence()?.first()?.take(160)).append('\n')
    t.cause?.let { append(describe(it, "$indent  ", depth + 1)) }
    t.suppressed.forEach { append(describe(it, "$indent  ", depth + 1)) }
}
