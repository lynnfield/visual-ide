package com.genovich.visualide.standalone

import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * A project's Kotlin sources as they were at a git revision, for `flow_diff`: the files under each
 * source root are written out of git (`git ls-tree`, `git show`) into a scratch directory, and
 * opened against the project's current classpath. No checkout, no second Gradle run.
 */
object GitRevision {

    class NotAvailable(message: String) : Exception(message)

    /**
     * Copies every `.kt` file under [sourceRoots] as it is at [revision] into [into], mirroring
     * their place in the repository, and returns the copied roots. A root outside the repository
     * is returned as it is (it isn't versioned with the project), and so is one git ignores
     * (sources the build generates).
     */
    fun materialize(projectDir: File, sourceRoots: List<Path>, revision: String, into: Path): List<Path> {
        val top = git(projectDir, "rev-parse", "--show-toplevel").getOrElse {
            throw NotAvailable("${projectDir.path} is not in a git repository, so there is no revision to compare with.")
        }.trim().let { File(it).toPath().toRealPath() }
        git(projectDir, "rev-parse", "--verify", "--quiet", "$revision^{commit}").getOrElse {
            throw NotAvailable("No commit named `$revision` in ${top}.")
        }
        return sourceRoots.map { root ->
            val real = root.toAbsolutePath().normalize().let { if (Files.exists(it)) it.toRealPath() else it }
            if (!real.startsWith(top)) return@map root
            val relative = top.relativize(real).toString().replace(File.separatorChar, '/')
            if (relative.isNotEmpty() && git(top.toFile(), "check-ignore", "-q", "--", relative).isSuccess) return@map root
            val files = git(top.toFile(), "ls-tree", "-r", "-z", "--name-only", revision, "--", relative.ifEmpty { "." })
                .getOrThrow().split('\u0000').filter { it.endsWith(".kt") }
            files.forEach { path ->
                val target = into.resolve(path)
                Files.createDirectories(target.parent)
                Files.write(target, gitBytes(top.toFile(), "show", "$revision:$path"))
            }
            into.resolve(relative).also { Files.createDirectories(it) }
        }
    }

    /** [gradle] with its source roots as they are at [revision], copied into [into]. */
    fun materialize(projectDir: File, gradle: GradleClasspath, revision: String, into: Path): GradleClasspath {
        val copied = (gradle.sourceRoots + gradle.wiringRoots).let { it.zip(materialize(projectDir, it, revision, into)).toMap() }
        return gradle.copy(
            sourceRoots = gradle.sourceRoots.map { copied.getValue(it) },
            commonSourceRoots = gradle.commonSourceRoots.map { copied.getValue(it) },
            wiringRoots = gradle.wiringRoots.map { copied.getValue(it) }, // which ports are T-functions, then
        )
    }

    private fun git(directory: File, vararg args: String): Result<String> =
        runCatching { String(gitBytes(directory, *args), Charsets.UTF_8) }

    private fun gitBytes(directory: File, vararg args: String): ByteArray {
        val process = ProcessBuilder(listOf("git") + args).directory(directory).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val out = process.inputStream.readAllBytes()
        check(process.waitFor() == 0) { "git ${args.joinToString(" ")} failed" }
        return out
    }
}
