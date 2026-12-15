import org.jetbrains.changelog.Changelog
import org.jetbrains.changelog.markdownToHTML
import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    java
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.intelliJPlatform) // IntelliJ Platform Gradle Plugin
    alias(libs.plugins.changelog) // Gradle Changelog Plugin
    alias(libs.plugins.composeCompiler) // Gradle Compose Compiler Plugin
//    alias(libs.plugins.composeMultiplatform)
}

group = providers.gradleProperty("pluginGroup").get()
version = providers.gradleProperty("pluginVersion").get()

kotlin {
    jvmToolchain(21)
}

// todo want to move to settings.gradle.kts
repositories {
    mavenCentral()

    // IntelliJ Platform Gradle Plugin Repositories Extension -
    // read more: https://plugins.jetbrains.com/docs/intellij/tools-intellij-platform-gradle-plugin-repositories-extension.html
    intellijPlatform {
        defaultRepositories()
    }
    // Needed for tests
    google()
}

// The real, published `com.genovich.components` jars the round-trip tests attach to their light
// project as a *library* (never to the test JVM's classpath: they'd drag kotlinx-coroutines in next
// to the IDE's own copy). The node palette is inferred from these signatures, so this is what keeps
// the generator from drifting away from the library again.
val componentsLibrary: Configuration by configurations.creating {
    isTransitive = false
}

// Configure Gradle IntelliJ Plugin
// Read more: https://plugins.jetbrains.com/docs/intellij/tools-intellij-platform-gradle-plugin.html
dependencies {
    // The host-free engine (model, codegen, IR); this plugin adds the UAST adapter and the UI.
    implementation(project(":engine"))

    componentsLibrary(libs.genovich.components.whileActive)
    componentsLibrary(libs.genovich.components.updateLoop)
    componentsLibrary(libs.genovich.components.oneOf)
    componentsLibrary(libs.genovich.components.action)
    componentsLibrary(libs.genovich.components.uistate)
    componentsLibrary(libs.genovich.components.combine)
    // what components 0.2.0 itself depends on, so StateFlow/MutableStateFlow resolve in tests
    componentsLibrary(libs.genovich.components.coroutines)
    // @Node/@Diagram, not published yet (see annotations/)
    componentsLibrary(project(":annotations"))

    testImplementation(libs.junit)
    testImplementation(libs.assertj.core)
//    testImplementation(libs.opentest4j)
//    testImplementation(libs.hamcrest)
//    testImplementation(libs.composeuitest)
//    testImplementation(libs.jewelstandalone)
    // Workaround for running tests on Windows and Linux
    // It provides necessary Skiko runtime native binaries
//    testImplementation(libs.skikoAwtRuntimeAll)

    intellijPlatform {
        create(
            providers.gradleProperty("platformType"),
            providers.gradleProperty("platformVersion")
        )

        // Compose support dependencies
        bundledModules(
            "intellij.libraries.skiko",
            "intellij.libraries.compose.foundation.desktop",
            "intellij.platform.jewel.foundation",
            "intellij.platform.jewel.ui",
            "intellij.platform.jewel.ideLafBridge",
            "intellij.platform.compose"
        )

        // Plugin Dependencies. Uses `platformBundledPlugins` property from the gradle.properties file for bundled IntelliJ Platform plugins.
        bundledPlugins(providers.gradleProperty("platformBundledPlugins").map { it.split(',') })

        // Plugin Dependencies. Uses `platformPlugins` property from the gradle.properties file for plugin from JetBrains Marketplace.
        plugins(providers.gradleProperty("platformPlugins").map { it.split(',') })

        testFramework(TestFrameworkType.Platform)
    }
}

// Configure IntelliJ Platform Gradle Plugin - read more: https://plugins.jetbrains.com/docs/intellij/tools-intellij-platform-gradle-plugin-extension.html
intellijPlatform {
    pluginConfiguration {
        name = providers.gradleProperty("pluginName")
        version = providers.gradleProperty("pluginVersion")

        // Extract the <!-- Plugin description --> section from README.md and provide for the plugin's manifest
        description = providers.fileContents(layout.projectDirectory.file("README.md")).asText.map {
            val start = "<!-- Plugin description -->"
            val end = "<!-- Plugin description end -->"

            with(it.lines()) {
                if (!containsAll(listOf(start, end))) {
                    throw GradleException("Plugin description section not found in README.md:\n$start ... $end")
                }
                subList(indexOf(start) + 1, indexOf(end)).joinToString("\n").let(::markdownToHTML)
            }
        }

        val changelog = project.changelog // local variable for configuration cache compatibility
        // Get the latest available change notes from the changelog file
        changeNotes = providers.gradleProperty("pluginVersion").map { pluginVersion ->
            with(changelog) {
                renderItem(
                    (getOrNull(pluginVersion) ?: getUnreleased())
                        .withHeader(false)
                        .withEmptySections(false),
                    Changelog.OutputType.HTML,
                )
            }
        }

        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
        }
    }

    signing {
        certificateChain = providers.environmentVariable("CERTIFICATE_CHAIN")
        privateKey = providers.environmentVariable("PRIVATE_KEY")
        password = providers.environmentVariable("PRIVATE_KEY_PASSWORD")
    }

    publishing {
        token = providers.environmentVariable("PUBLISH_TOKEN")
        // The pluginVersion is based on the SemVer (https://semver.org) and supports pre-release labels, like 2.1.7-alpha.3
        // Specify pre-release label to publish the plugin in a custom Release Channel automatically. Read more:
        // https://plugins.jetbrains.com/docs/intellij/deployment.html#specifying-a-release-channel
        channels = providers.gradleProperty("pluginVersion")
            .map { listOf(it.substringAfter('-', "").substringBefore('.').ifEmpty { "default" }) }
    }

    pluginVerification {
        ides {
            create(
                providers.gradleProperty("platformType"),
                providers.gradleProperty("platformVersion")
            )
        }
    }
}

// Configure Gradle Changelog Plugin - read more: https://github.com/JetBrains/gradle-changelog-plugin
changelog {
    groups.empty()
    repositoryUrl = providers.gradleProperty("pluginRepositoryUrl")
}

tasks {
    test {
        val componentsJars: FileCollection = componentsLibrary
        inputs.files(componentsJars).withPropertyName("componentsLibrary")
        jvmArgumentProviders.add(CommandLineArgumentProvider {
            listOf("-Dvisualide.componentsLibrary=${componentsJars.asPath}")
        })
    }

    publishPlugin {
        dependsOn(patchChangelog)
    }
}

// do not run Plugin Verifier in the template itself
tasks.getByName("verifyPlugin").enabled = false
