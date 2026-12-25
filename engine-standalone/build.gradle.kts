// The headless engine: ../engine's sources behind a second host adapter, on the standalone Kotlin
// Analysis API from Maven Central, with the analysed project's classpath read from Gradle. What the
// Claude plugin's MCP server and hook (M3) will run; no IntelliJ install involved.
//
// A build of its own, not a module of the root build, because of the Kotlin version: the Analysis
// API is only published from 2.5.0 and needs a 2.5 compiler to read, while the frozen IntelliJ
// plugin stays on 2.2.21 to match its platform. The engine is pure Kotlin, so this build compiles
// its sources directly instead of depending on the root build's :engine.
plugins {
    kotlin("jvm") version "2.5.0"
    application
}

// The engine release the Claude plugin downloads (claude-plugin/scripts/engine-version): bump both
// together (and plugin.json); merging to main publishes release `engine-v<version>`
// (.github/workflows/engine-release.yml).
version = "0.3.11"

kotlin {
    jvmToolchain(21)
}

sourceSets.main {
    kotlin.srcDir("../engine/src/main/kotlin")
    resources.srcDir("../engine/src/main/resources")
}

// The real, published `com.genovich.components` jars (and the stdlib) the tests analyse GuessGame
// against, the same set the plugin tests attach: handed to the test JVM as a path, never put on its
// own classpath.
val componentsLibrary: Configuration by configurations.creating {
    isTransitive = false
}

val componentsVersion = "0.2.0"

dependencies {
    implementation("org.jetbrains.kotlin:kotlin-analysis-api:2.5.0")
    // Resolves `@Serializable` classes' generated members (StandaloneProject); the unshaded build of the
    // plugin, to match the Analysis API's own compiler classes.
    implementation("org.jetbrains.kotlin:kotlin-serialization-compiler-plugin:2.5.0") { isTransitive = false }
    // The compiler classes registering it takes: at run time they come with kotlin-analysis-api.
    compileOnly("org.jetbrains.kotlin:kotlin-analysis-api-implementation:2.5.0")
    compileOnly("org.jetbrains.kotlin:kotlin-analysis-api-platform-interface:2.5.0")
    compileOnly("org.jetbrains.kotlin:kotlin-analysis-api-standalone-implementation:2.5.0")
    // JSON for the MCP server's protocol (the runtime only: no serialization plugin needed).
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")

    componentsLibrary("com.genovich.components:action-jvm:$componentsVersion")
    componentsLibrary("com.genovich.components:uistate-jvm:$componentsVersion")
    componentsLibrary("com.genovich.components:combine-jvm:$componentsVersion")
    componentsLibrary("com.genovich.components:update-loop-jvm:$componentsVersion")
    componentsLibrary("com.genovich.components:one-of-jvm:$componentsVersion")
    componentsLibrary("com.genovich.components:while-active-jvm:$componentsVersion")
    // Not used by GuessGame: the palette test reads the real `parallel` (a race, M6).
    componentsLibrary("com.genovich.components:parallel-jvm:$componentsVersion")
    componentsLibrary("org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.9.0")
    componentsLibrary("org.jetbrains.kotlin:kotlin-stdlib:2.2.21")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.assertj:assertj-core:3.27.6")
}

application {
    mainClass.set("com.genovich.visualide.standalone.MainKt")
    applicationName = "visual-ide-engine"
    // The hook's report reaches Claude through stdout: UTF-8 whatever the machine's locale.
    applicationDefaultJvmArgs = listOf("-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8")
}

tasks.jar {
    manifest { attributes("Implementation-Version" to project.version) }
}

// show_flow embeds the graph into the standalone viewer: ship the page inside the engine.
tasks.processResources {
    from("../viewer/visual-ide-viewer.html")
}

// The release asset the plugin's launcher downloads: a .tar.gz unpacks with stock tools everywhere.
tasks.distTar {
    compression = Compression.GZIP
    archiveExtension.set("tar.gz")
}

tasks.test {
    val componentsJars: FileCollection = componentsLibrary
    inputs.files(componentsJars).withPropertyName("componentsLibrary")
    // The GuessGame sources the tests parse: the demo project, @Node/@Diagram, the imports variant.
    inputs.dir("../demo/GuessGameDemo/src/main/kotlin").withPropertyName("demoSources")
    inputs.dir("../annotations/src/main/kotlin").withPropertyName("annotationSources")
    inputs.dir("../plugin/src/test/testData").withPropertyName("pluginTestData")
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf("-Dvisualide.componentsLibrary=${componentsJars.asPath}")
    })
    systemProperty("visualide.repoRoot", rootDir.parentFile.absolutePath)
    // Spawns the demo project's own Gradle (GradleClasspathTest): give it room and time.
    maxHeapSize = "2g"
}
