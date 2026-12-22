package com.genovich.visualide.standalone

import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The hook's classpath cache: build files invalidate it, sources and build output don't. */
class ClasspathCacheTest {

    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun `only build files change the fingerprint`() {
        val root = temporary.newFolder("project")
        File(root, "settings.gradle.kts").writeText("rootProject.name = \"p\"")
        File(root, "app").mkdirs()
        File(root, "app/build.gradle.kts").writeText("plugins { }")
        val before = ClasspathCache.fingerprintOf(root)

        File(root, "app/src/main/kotlin").mkdirs()
        File(root, "app/src/main/kotlin/A.kt").writeText("class A")
        File(root, "app/build/tmp").mkdirs()
        File(root, "app/build/tmp/x.gradle").writeText("ignored: build output")
        assertThat(ClasspathCache.fingerprintOf(root)).isEqualTo(before)

        File(root, "app/build.gradle.kts").writeText("plugins { kotlin(\"jvm\") }")
        assertThat(ClasspathCache.fingerprintOf(root)).isNotEqualTo(before)
    }

    @Test
    fun `a source edit in an included build changes its fingerprint`() {
        val included = temporary.newFolder("components")
        val source = File(included, "action/src/commonMain/kotlin/Action.kt").apply { parentFile.mkdirs(); writeText("class Action") }
        val before = ClasspathCache.includedSourcesFingerprintOf(listOf(included))

        File(included, "action/build/libs").mkdirs()
        File(included, "action/build/libs/Generated.kt").writeText("ignored: build output")
        assertThat(ClasspathCache.includedSourcesFingerprintOf(listOf(included))).isEqualTo(before)

        source.writeText("abstract class Action")
        assertThat(ClasspathCache.includedSourcesFingerprintOf(listOf(included))).isNotEqualTo(before)
    }

    @Test
    fun `the Gradle root is the nearest settings file up`() {
        val root = temporary.newFolder("multi")
        File(root, "settings.gradle").writeText("")
        val source = File(root, "app/src/main/kotlin/A.kt").apply { parentFile.mkdirs(); writeText("class A") }
        File(root, "app/build.gradle").writeText("")
        assertThat(GradleRoot.of(source.toPath())).isEqualTo(root)
    }
}
