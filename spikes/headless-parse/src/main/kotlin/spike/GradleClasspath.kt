package spike

import java.io.File
import java.nio.file.Path

/** The project's compile classpath and source roots, as Gradle reports them (no IDE involved). */
data class GradleClasspath(val classpath: List<Path>, val sourceRoots: List<Path>, val jvmTarget: String?) {
    companion object {
        fun read(projectDir: File): GradleClasspath {
            val initScript = File.createTempFile("visual-ide-classpath", ".init.gradle").apply {
                deleteOnExit()
                writeText(GradleClasspath::class.java.getResource("/visual-ide-classpath.init.gradle")!!.readText())
            }
            val wrapper = File(projectDir, "gradlew")
            val command = listOf(
                if (wrapper.exists()) wrapper.path else "gradle",
                "-q", "--console=plain", "--init-script", initScript.path, "visualIdeClasspath",
            )
            val process = ProcessBuilder(command).directory(projectDir).redirectErrorStream(true).start()
            val lines = process.inputStream.bufferedReader().readLines()
            check(process.waitFor() == 0) { "Gradle failed:\n" + lines.joinToString("\n") }
            fun pathsOf(prefix: String) = lines.filter { it.startsWith(prefix) }
                .map { File(it.removePrefix(prefix)).toPath() }.distinct()
            return GradleClasspath(
                pathsOf("CP "),
                pathsOf("SRC "),
                lines.firstOrNull { it.startsWith("JVM_TARGET ") }?.removePrefix("JVM_TARGET "),
            )
        }
    }
}
