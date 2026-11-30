package com.genovich.visualide

import com.genovich.visualide.actions.ConstructKind
import com.genovich.visualide.actions.LoopKind
import com.genovich.visualide.actions.ScopeKind
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ContentEntry
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.PsiTestUtil
import java.io.File

/**
 * The light test project every fixture-based test runs in. `BasePlatformTestCase`'s default
 * project has no Kotlin runtime at all, so this attaches:
 * - the real `kotlin-stdlib.jar`, so `run { }` (which [com.genovich.visualide.actions.Passing]
 *   matches on) resolves the way it does in a real project, and
 * - the real, published `com.genovich.components` jars (the `componentsLibrary` configuration in
 *   `plugin/build.gradle.kts`), so library-derived nodes such as `whileActive` are inferred from
 *   the actual library signatures rather than from hand-written stubs.
 */
object ComponentsProjectDescriptor : LightProjectDescriptor() {
    private const val COMPONENTS_LIBRARY_PROPERTY = "visualide.componentsLibrary"

    override fun configureModule(module: Module, model: ModifiableRootModel, contentEntry: ContentEntry) {
        val stdlibJar = checkNotNull(PathManager.getJarPathForClass(Unit::class.java)) {
            "could not locate kotlin-stdlib.jar on the runtime classpath"
        }
        PsiTestUtil.addLibrary(module, stdlibJar)

        componentsJars().forEach { jar ->
            PsiTestUtil.addLibrary(module, "components-${jar.nameWithoutExtension}", jar.parent, jar.name)
        }
    }

    private fun componentsJars(): List<File> {
        val path = checkNotNull(System.getProperty(COMPONENTS_LIBRARY_PROPERTY)) {
            "-D$COMPONENTS_LIBRARY_PROPERTY is not set; run tests through Gradle (:plugin:test)"
        }
        return path.split(File.pathSeparatorChar).filter { it.isNotBlank() }.map(::File)
    }
}

/**
 * What the palette is expected to infer for the real `com.genovich.components.whileActive`
 * (`suspend inline fun whileActive(block: () -> Unit): Nothing`). Only tests spell this out — the
 * plugin itself never names it; [ScopeKindDiscoveryTest] checks that discovery really produces it.
 */
val WHILE_ACTIVE = ScopeKind("com.genovich.components.whileActive", ScopeKind.Returns.Nothing)

/**
 * What the palette is expected to infer for the real `updateLoopUntil`
 * (`suspend inline fun <S, R> updateLoopUntil(initial: S, step: (S) -> OneOf<S, R>): R`): loop again
 * with `OneOf.First`, exit with `OneOf.Second`. Checked against discovery in [StateLoopTest].
 */
val UPDATE_LOOP_UNTIL = LoopKind(
    fqName = "com.genovich.components.updateLoopUntil",
    again = ConstructKind("com.genovich.components.OneOf.First", isGeneric = true),
    exit = ConstructKind("com.genovich.components.OneOf.Second", isGeneric = true),
)
