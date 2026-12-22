package com.genovich.visualide.standalone

import org.jetbrains.kotlin.analysis.api.KaImplementationDetail
import org.jetbrains.kotlin.analysis.api.KaPlatformInterface
import org.jetbrains.kotlin.analysis.api.platform.projectStructure.KotlinCompilerPluginsProvider
import org.jetbrains.kotlin.analysis.api.standalone.StandaloneAnalysisAPISessionBuilder
import org.jetbrains.kotlin.analysis.api.standalone.base.declarations.KotlinStandaloneFirCompilerPluginsProvider
import org.jetbrains.kotlin.cli.extensionsStorage
import org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar
import org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlinx.serialization.compiler.extensions.SerializationComponentRegistrar

/**
 * kotlinx.serialization's compiler plugin, so `Document.serializer()` resolves. A project's own
 * compiler plugins aren't run, but this one is common in Multiplatform code and does nothing without
 * `@Serializable` classes.
 *
 * The standalone Analysis API has no stable way to add a compiler plugin (its own function for it is
 * hidden), so this registers the service that function did. Look here first when bumping the Analysis API.
 */
@OptIn(
    KaPlatformInterface::class,
    KaImplementationDetail::class,
    ExperimentalCompilerApi::class,
    CompilerConfiguration.Internals::class,
)
internal fun StandaloneAnalysisAPISessionBuilder.registerSerializationPlugin() {
    val configuration = CompilerConfiguration().apply {
        extensionsStorage = CompilerPluginRegistrar.ExtensionStorage()
        add(CompilerPluginRegistrar.COMPILER_PLUGIN_REGISTRARS, SerializationComponentRegistrar())
    }
    registerProjectService(KotlinCompilerPluginsProvider::class.java, KotlinStandaloneFirCompilerPluginsProvider(configuration))
}
