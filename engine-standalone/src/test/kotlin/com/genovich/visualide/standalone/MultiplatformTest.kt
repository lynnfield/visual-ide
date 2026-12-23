package com.genovich.visualide.standalone

import org.assertj.core.api.Assertions.assertThat
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.ClassRule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * A Kotlin Multiplatform project the way a real app has it (docs/multiplatform.md): the configuration
 * cache on, `expect`/`actual`, `@Serializable`, generated sources, an included build, a JVM module on
 * top and a module with no JVM target. Runs the project's Gradle, like [GradleClasspathTest].
 */
class MultiplatformTest {

    companion object {
        @ClassRule
        @JvmField
        val temporary = TemporaryFolder()

        private lateinit var root: File
        private lateinit var gradle: GradleClasspath
        private lateinit var project: StandaloneProject

        private fun write(path: String, text: String) =
            File(root, path).apply { parentFile.mkdirs() }.writeText(text.trimIndent())

        @BeforeClass
        @JvmStatic
        fun open() {
            root = temporary.newFolder("kmp").canonicalFile
            val demo = File(GuessGameHeadlessTest.repoRoot, "demo/GuessGameDemo")
            File(demo, "gradlew").copyTo(File(root, "gradlew")).setExecutable(true)
            File(demo, "gradle").copyRecursively(File(root, "gradle"))

            val repositories = "dependencyResolutionManagement { repositories { mavenCentral() } }"
            write("settings.gradle.kts", """
                rootProject.name = "kmp"
                $repositories
                include(":shared", ":server", ":web")
                includeBuild("library")
            """)
            write("gradle.properties", "org.gradle.configuration-cache=true")
            write("build.gradle.kts", """
                plugins {
                    kotlin("multiplatform") version "2.2.21" apply false
                    kotlin("jvm") version "2.2.21" apply false
                    kotlin("plugin.serialization") version "2.2.21" apply false
                }
            """)
            write("library/settings.gradle.kts", "rootProject.name = \"library\"\n$repositories")
            write("library/build.gradle.kts", """
                plugins { kotlin("jvm") version "2.2.21" }
                group = "included"
                version = "1"
            """)
            write("library/src/main/kotlin/Library.kt", "package included\n\nfun fromTheIncludedBuild(): Int = 1\n")
            write("shared/build.gradle.kts", """
                plugins {
                    kotlin("multiplatform")
                    kotlin("plugin.serialization")
                }
                val generate by tasks.registering {
                    val out = layout.buildDirectory.dir("generated/config")
                    outputs.dir(out)
                    doLast { out.get().file("Generated.kt").asFile.writeText("package app\n\nconst val GENERATED = 1\n") }
                }
                kotlin {
                    jvm()
                    js { nodejs() }
                    sourceSets {
                        commonMain {
                            kotlin.srcDir(generate)
                            dependencies {
                                implementation("com.genovich.components:action:0.2.0")
                                implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
                            }
                        }
                        jvmMain.dependencies { implementation("included:library:1") }
                    }
                }
            """)
            write("shared/src/commonMain/kotlin/Shared.kt", """
                package app

                import com.genovich.components.Action
                import kotlinx.serialization.Serializable
                import kotlinx.serialization.json.Json

                @Serializable
                data class Document(val name: String)

                expect fun platformName(): String

                fun encoded(): String = Json.encodeToString(Document.serializer(), Document(platformName() + GENERATED))

                class Greet(val load: Action<Int, String>, val show: Action<String, Unit>) : Action<Int, Unit>() {
                    override suspend fun invoke(input: Int) {
                        show(load(input))
                    }
                }
            """)
            write("shared/src/jvmMain/kotlin/Platform.kt", """
                package app

                import included.fromTheIncludedBuild

                actual fun platformName(): String = "jvm" + fromTheIncludedBuild()
            """)
            write("server/build.gradle.kts", """
                plugins { kotlin("jvm") }
                dependencies { implementation(project(":shared")) }
            """)
            write("server/src/main/kotlin/Server.kt", "package server\n\nfun serve(): String = app.encoded()\n")
            write("web/build.gradle.kts", """
                plugins { kotlin("multiplatform") }
                kotlin { js { nodejs() } }
            """)
            write("web/src/jsMain/kotlin/Web.kt", "package web\n\nimport com.genovich.components.Show\n\nval greet = app.Greet(load, Show(greeting))\n")

            gradle = GradleClasspath.read(root)
            project = StandaloneProject.open(gradle)
        }

        @AfterClass
        @JvmStatic
        fun close() {
            if (::project.isInitialized) project.close()
        }
    }

    @Test
    fun readsTheJvmTargetsSources() {
        assertThat(gradle.sourceRoots.map { it.toFile().canonicalFile.relativeTo(root).path }).containsExactlyInAnyOrder(
            "shared/src/commonMain/kotlin", "shared/build/generated/config", "shared/src/jvmMain/kotlin", "server/src/main/kotlin",
        )
        assertThat(gradle.commonSourceRoots.map { it.toFile().canonicalFile.relativeTo(root).path })
            .containsExactlyInAnyOrder("shared/src/commonMain/kotlin", "shared/build/generated/config")
        assertThat(gradle.skippedModules).contains(":web").doesNotContain(":shared", ":server")
        assertThat(gradle.wiringRoots.map { it.toFile().canonicalFile.relativeTo(root).path })
            .describedAs("what the engine can't open, for its wiring").containsExactly("web/src/jsMain/kotlin")
        assertThat(gradle.includedBuilds.map { it.toFile().canonicalFile }).containsExactly(File(root, "library"))
        assertThat(gradle.classpath.map { it.toFile().canonicalFile })
            .describedAs("the included build's jar, built; not the jar of a module whose sources are read")
            .anyMatch { it.startsWith(File(root, "library")) && it.isFile }
            .noneMatch { it.startsWith(File(root, "shared")) }
    }

    @Test
    fun reportsNoCompilerErrorsInCodeThatCompiles() {
        assertThat(project.files.map { it.name })
            .containsExactlyInAnyOrder("Generated.kt", "Shared.kt", "Platform.kt", "Server.kt")
        project.files.forEach { assertThat(project.compilerErrors(it)).describedAs(it.name).isEmpty() }
    }

    @Test
    fun stillReportsRealErrors() {
        val broken = temporary.newFolder("broken")
        File(broken, "Broken.kt").writeText("package app\n\nval wrong: Int = platformName()\nval missing = Document.serialiser()\n")
        // A Path is an Iterable of its names: `+` would add those.
        fun List<java.nio.file.Path>.with(root: File) = plusElement(root.toPath())
        StandaloneProject.open(gradle.copy(sourceRoots = gradle.sourceRoots.with(broken), commonSourceRoots = gradle.commonSourceRoots.with(broken))).use {
            val errors = it.compilerErrors(it.files.single { file -> file.name == "Broken.kt" })
            assertThat(errors.map { error -> error.substringBefore(':') }).containsExactly("INITIALIZER_TYPE_MISMATCH", "UNRESOLVED_REFERENCE")
        }
    }

    @Test
    fun readsAFlowInCommonCode() {
        val greet = project.definitions().single { it.definition.name == "Greet" }
        assertThat(greet.bodyError).isNull()
        assertThat(greet.definition.body?.map { it::class.simpleName }).containsExactly("Passing", "Action", "Action")
    }

    @Test
    fun generatedTestsGoToTheJvmTests() {
        assertThat(gradle.testRoots.map { it.toFile().relativeTo(root).path }).containsExactly("shared/src/jvmTest/kotlin")
        val request = """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"record","arguments":{"class":"Greet"}}}"""
        val out = java.io.ByteArrayOutputStream()
        McpServer("$request\n".reader().buffered(), java.io.PrintStream(out, true), root.toPath(), openProject = { StandaloneProject.open(gradle) }).run()
        assertThat(File(root, "shared/src/jvmTest/kotlin/app/GreetRecording.kt")).describedAs(out.toString()).exists()
        assertThat(File(root, "shared/src/jvmTest/kotlin/app/RunJournal.kt")).exists()
    }

    @Test
    fun comparesWithARevision() {
        fun git(vararg args: String) = assertThat(
            ProcessBuilder("git", "-c", "user.name=t", "-c", "user.email=t@t", "-c", "commit.gpgsign=false", *args)
                .directory(root).redirectErrorStream(true).start().also { it.inputStream.readAllBytes() }.waitFor(),
        ).describedAs(args.joinToString(" ")).isZero()
        write(".gitignore", "build/\n.gradle/\n.kotlin/\n")
        git("init", "-q")
        git("add", "-A")
        git("commit", "-q", "-m", "base")

        val before = GitRevision.materialize(root, gradle, "HEAD", temporary.newFolder("scratch").toPath())

        assertThat(before.commonSourceRoots).hasSize(2).isSubsetOf(before.sourceRoots)
        StandaloneProject.open(before).use { old ->
            assertThat(old.files.map { it.name }).describedAs("generated sources aren't in git: read from the build").contains("Generated.kt")
            old.files.forEach { assertThat(old.compilerErrors(it)).describedAs(it.name).isEmpty() }
            assertThat(listOf(old, project).map { it.definitions().single { found -> found.definition.name == "Greet" }.definition.portDefaults.keys })
                .describedAs("the revision's own wiring counts, or every T-function would look new")
                .containsExactly(setOf("show"), setOf("show"))
        }
    }
}
