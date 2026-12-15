package com.genovich.visualide.standalone

import java.io.File
import java.nio.file.Path

/**
 * A Gradle project's main compile classpath, Kotlin source roots and JVM target, as Gradle itself
 * reports them: the project's own wrapper runs with an injected init script
 * (`visual-ide-classpath.init.gradle`), so its build files stay untouched and no IDE is involved.
 * JVM projects and Android modules (see the init script, and docs/spike-headless-parse.md for what
 * Android needs). Reading it runs a Gradle build: about a second with a warm daemon.
 */
data class GradleClasspath(
    val classpath: List<Path>,
    val sourceRoots: List<Path>,
    val jvmTarget: String?,
) {
    companion object {
        private const val INIT_SCRIPT = "/visual-ide-classpath.init.gradle"

        fun read(projectDir: File): GradleClasspath {
            val initScript = File.createTempFile("visual-ide-classpath", ".init.gradle").apply {
                deleteOnExit()
                writeText(checkNotNull(GradleClasspath::class.java.getResource(INIT_SCRIPT)).readText())
            }
            val wrapper = File(projectDir, if (isWindows) "gradlew.bat" else "gradlew")
            val command = listOf(
                if (wrapper.exists()) wrapper.absolutePath else "gradle",
                "-q", "--console=plain", "--init-script", initScript.path, "visualIdeClasspath",
            )
            val process = ProcessBuilder(command).directory(projectDir).redirectErrorStream(true).start()
            val lines = process.inputStream.bufferedReader().readLines()
            check(process.waitFor() == 0) { "Gradle failed in $projectDir:\n" + lines.joinToString("\n") }
            return parse(lines)
        }

        /** The init script's output: `CP <path>`, `SRC <path>`, `JVM_TARGET <version>` lines. */
        internal fun parse(lines: List<String>): GradleClasspath {
            fun pathsOf(prefix: String) = lines
                .filter { it.startsWith(prefix) }
                .map { File(it.removePrefix(prefix)).toPath() }
                .distinct()
            return GradleClasspath(
                classpath = pathsOf("CP "),
                sourceRoots = pathsOf("SRC "),
                jvmTarget = lines.firstOrNull { it.startsWith("JVM_TARGET ") }?.removePrefix("JVM_TARGET "),
            )
        }

        private val isWindows = System.getProperty("os.name").startsWith("Windows")
    }
}
