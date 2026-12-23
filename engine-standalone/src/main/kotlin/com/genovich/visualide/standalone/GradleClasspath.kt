package com.genovich.visualide.standalone

import java.io.File
import java.nio.file.Path

/**
 * A Gradle project's main compile classpath, Kotlin source roots and JVM target, as Gradle itself
 * reports them: the project's own wrapper runs with an injected init script
 * (`visual-ide-classpath.init.gradle`), so its build files stay untouched and no IDE is involved.
 * JVM projects, Kotlin Multiplatform modules with a JVM target, and Android modules (see the init
 * script, docs/spike-headless-parse.md for what Android needs and docs/multiplatform.md for
 * Multiplatform). Reading it runs a Gradle build: about a second with a warm daemon.
 */
data class GradleClasspath(
    val classpath: List<Path>,
    val sourceRoots: List<Path>,
    val jvmTarget: String?,
    /** The [sourceRoots] shared between a Multiplatform module's targets (`commonMain`, ...): `expect`s live here. */
    val commonSourceRoots: List<Path> = emptyList(),
    /** Multiplatform modules without a JVM target (`:ui`): the engine can't read them. */
    val skippedModules: List<String> = emptyList(),
    /** Included builds' directories: their jars are on [classpath], so their sources can make it stale. */
    val includedBuilds: List<Path> = emptyList(),
    /** Each Multiplatform module's JVM test source folder (`shared/src/jvmTest/kotlin`): where generated tests go. */
    val testRoots: List<Path> = emptyList(),
    /**
     * Source folders of Multiplatform targets the engine can't open (`wasmJsMain`, a module in
     * [skippedModules]). An app often wires its flows there, so their syntax is read ([WiringReader]).
     */
    val wiringRoots: List<Path> = emptyList(),
) {
    /** The lines [parse] reads back. */
    fun format(): List<String> = buildList {
        classpath.forEach { add("CP $it") }
        (sourceRoots - commonSourceRoots.toSet()).forEach { add("SRC $it") }
        commonSourceRoots.forEach { add("COMMON $it") }
        jvmTarget?.let { add("JVM_TARGET $it") }
        skippedModules.forEach { add("SKIP $it") }
        includedBuilds.forEach { add("INCLUDED $it") }
        testRoots.forEach { add("TESTS $it") }
        wiringRoots.forEach { add("WIRING $it") }
    }

    companion object {
        private const val INIT_SCRIPT = "/visual-ide-classpath.init.gradle"

        internal val initScriptText: String by lazy {
            checkNotNull(GradleClasspath::class.java.getResource(INIT_SCRIPT)).readText()
        }

        fun read(projectDir: File): GradleClasspath {
            val initScript = File.createTempFile("visual-ide-classpath", ".init.gradle").apply {
                deleteOnExit()
                writeText(initScriptText)
            }
            val wrapper = File(projectDir, if (isWindows) "gradlew.bat" else "gradlew")
            val command = listOf(
                if (wrapper.exists()) wrapper.absolutePath else "gradle",
                "-q", "--console=plain",
                // The task reads the project model while it runs, which the cache forbids. As a
                // property, not `--no-configuration-cache`: a Gradle too old for it doesn't mind.
                "-Dorg.gradle.configuration-cache=false",
                "--init-script", initScript.path, "visualIdeClasspath",
            )
            val process = ProcessBuilder(command).directory(projectDir).redirectErrorStream(true)
                .apply { projectJavaHome(System.getenv(), environment()) }
                .start()
            val lines = process.inputStream.bufferedReader().readLines()
            check(process.waitFor() == 0) { "Gradle failed in $projectDir:\n" + lines.joinToString("\n") }
            return parse(lines)
        }

        /**
         * The launcher (`claude-plugin/scripts/engine`) may point `JAVA_HOME` at a JDK 21 it found
         * for the engine itself; the project's Gradle should still run on the JDK the user chose. It
         * passes that one on as `VISUAL_IDE_PROJECT_JAVA_HOME` (empty when `JAVA_HOME` was unset),
         * and this puts it back into [processEnvironment]. Without the variable nothing changes.
         */
        internal fun projectJavaHome(engineEnvironment: Map<String, String>, processEnvironment: MutableMap<String, String>) {
            val original = engineEnvironment[PROJECT_JAVA_HOME] ?: return
            processEnvironment.remove(PROJECT_JAVA_HOME)
            if (original.isEmpty()) processEnvironment.remove("JAVA_HOME") else processEnvironment["JAVA_HOME"] = original
        }

        private const val PROJECT_JAVA_HOME = "VISUAL_IDE_PROJECT_JAVA_HOME"

        /**
         * The init script's output, a line each: `CP <path>`, `SRC <path>`, `COMMON <path>` (a source
         * root too), `JVM_TARGET <version>`, `SKIP <module>`, `INCLUDED <dir>`,
         * `TESTS <dir>`, `WIRING <dir>`. Anything else is noise.
         */
        internal fun parse(lines: List<String>): GradleClasspath {
            fun pathsOf(prefix: String) = lines
                .filter { it.startsWith(prefix) }
                .map { File(it.removePrefix(prefix)).toPath() }
                .distinct()
            return GradleClasspath(
                classpath = pathsOf("CP "),
                sourceRoots = (pathsOf("SRC ") + pathsOf("COMMON ")).distinct(),
                jvmTarget = lines.firstOrNull { it.startsWith("JVM_TARGET ") }?.removePrefix("JVM_TARGET "),
                commonSourceRoots = pathsOf("COMMON "),
                skippedModules = lines.filter { it.startsWith("SKIP ") }.map { it.removePrefix("SKIP ") }.distinct(),
                includedBuilds = pathsOf("INCLUDED "),
                testRoots = pathsOf("TESTS "),
                wiringRoots = pathsOf("WIRING "),
            )
        }

        private val isWindows = System.getProperty("os.name").startsWith("Windows")
    }
}
