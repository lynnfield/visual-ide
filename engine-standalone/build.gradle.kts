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

kotlin {
    jvmToolchain(21)
}

sourceSets.main {
    kotlin.srcDir("../engine/src/main/kotlin")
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

    componentsLibrary("com.genovich.components:action-jvm:$componentsVersion")
    componentsLibrary("com.genovich.components:uistate-jvm:$componentsVersion")
    componentsLibrary("com.genovich.components:combine-jvm:$componentsVersion")
    componentsLibrary("com.genovich.components:update-loop-jvm:$componentsVersion")
    componentsLibrary("com.genovich.components:one-of-jvm:$componentsVersion")
    componentsLibrary("com.genovich.components:while-active-jvm:$componentsVersion")
    componentsLibrary("org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.9.0")
    componentsLibrary("org.jetbrains.kotlin:kotlin-stdlib:2.2.21")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.assertj:assertj-core:3.27.6")
}

application {
    mainClass.set("com.genovich.visualide.standalone.MainKt")
    applicationName = "visual-ide-engine"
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
