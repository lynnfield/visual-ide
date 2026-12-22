package com.genovich.visualide.standalone

import java.io.File
import java.nio.file.Path
import java.security.MessageDigest

/**
 * [GradleClasspath.read] runs a Gradle build: about a second with a warm daemon, ten or more with a
 * cold one. The hook runs on every edit, so the result is cached on disk per project and read again
 * only when a build file changes (any `*.gradle`, `*.gradle.kts`, `gradle.properties` or
 * `*.versions.toml` under the project, outside build output). Source edits never invalidate it:
 * the analysis session reads the sources fresh each time. The exception is an included build
 * (`includeBuild`): the project sees its jars, so an edit of its sources means building them again.
 */
class ClasspathCache(private val directory: File) {

    fun read(projectDir: File): GradleClasspath {
        val root = projectDir.canonicalFile
        // The init script too: a newer engine may ask Gradle for more than an older one cached.
        val fingerprint = sha256(fingerprintOf(root) + GradleClasspath.initScriptText)
        val entry = File(directory, sha256(root.path).take(16) + ".classpath")
        if (entry.isFile) {
            val lines = entry.readLines()
            if (lines.firstOrNull() == "FINGERPRINT $fingerprint") {
                val cached = GradleClasspath.parse(lines.drop(1))
                // A dependency jar deleted since (a Gradle cache cleanup) means read again.
                if (cached.classpath.all { it.toFile().exists() } && lines.getOrNull(1) == sourcesLineOf(cached)) return cached
            }
        }
        val fresh = GradleClasspath.read(root)
        directory.mkdirs()
        entry.writeText(
            (listOf("FINGERPRINT $fingerprint", sourcesLineOf(fresh)) + fresh.format()).joinToString("\n", postfix = "\n"),
        )
        return fresh
    }

    companion object {
        /** `$VISUAL_IDE_CACHE`, else the plugin's data directory, else `~/.cache/visual-ide`. */
        fun default(): ClasspathCache = ClasspathCache(
            System.getenv("VISUAL_IDE_CACHE")?.let(::File)
                ?: System.getenv("CLAUDE_PLUGIN_DATA")?.let { File(it, "cache") }
                ?: File(System.getProperty("user.home"), ".cache/visual-ide"),
        )

        private val skippedDirectories = setOf("build", ".gradle", ".git", ".idea", "node_modules", "out", ".kotlin")

        internal fun fingerprintOf(root: File): String {
            val buildFiles = root.walkTopDown()
                .onEnter { it == root || it.name !in skippedDirectories }
                .maxDepth(4)
                .filter { it.isFile && isBuildFile(it.name) }
                .sortedBy { it.path }
                .joinToString("\n") { "${it.relativeTo(root)} ${it.length()} ${it.lastModified()}" }
            return sha256(buildFiles)
        }

        private fun sourcesLineOf(gradle: GradleClasspath) = "INCLUDED_SOURCES " + includedSourcesFingerprintOf(gradle.includedBuilds.map { it.toFile() })

        /** Changes with any source or build file of the [includedBuilds]. */
        internal fun includedSourcesFingerprintOf(includedBuilds: List<File>): String = sha256(
            includedBuilds.sortedBy { it.path }.joinToString("\n") { build ->
                build.walkTopDown()
                    .onEnter { it == build || it.name !in skippedDirectories }
                    .filter { it.isFile && (it.extension == "kt" || it.extension == "java" || isBuildFile(it.name)) }
                    .sortedBy { it.path }
                    .joinToString("\n") { "$it ${it.length()} ${it.lastModified()}" }
            },
        )

        private fun isBuildFile(name: String) =
            name.endsWith(".gradle") || name.endsWith(".gradle.kts") ||
                name == "gradle.properties" || name.endsWith(".versions.toml")

        private fun sha256(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

/** Where a path's Gradle project starts: the nearest directory up with a settings file, else a build file. */
object GradleRoot {
    fun of(path: Path): File? {
        val start = path.toAbsolutePath().normalize().toFile().let { if (it.isDirectory) it else it.parentFile }
        val ancestors = generateSequence(start) { it.parentFile }.toList()
        return ancestors.firstOrNull { dir -> settingsFiles.any { File(dir, it).isFile } }
            ?: ancestors.firstOrNull { dir -> buildFiles.any { File(dir, it).isFile } }
    }

    private val settingsFiles = listOf("settings.gradle.kts", "settings.gradle")
    private val buildFiles = listOf("build.gradle.kts", "build.gradle")
}
