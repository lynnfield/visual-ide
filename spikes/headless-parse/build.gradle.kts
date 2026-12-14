// Throwaway spike (docs/spike-headless-parse.md): run the plugin's parse/palette engine outside
// IntelliJ, on the standalone Kotlin Analysis API from Maven Central. Standalone build on purpose,
// so it doesn't touch the IntelliJ plugin's Gradle setup.
plugins {
    kotlin("jvm") version "2.5.0"
    kotlin("plugin.compose") version "2.5.0"
    application
}

kotlin {
    jvmToolchain(21)
}

// The engine, compiled unchanged from the plugin's sources: the IR, the nodes, the palette. Only
// the UAST adapter (KotlinAnalysis.kt) and the IntelliJ UI are left out; src/main/kotlin/spike holds
// the standalone twin of KotlinAnalysis, src/main/kotlin/stubs the few IntelliJ/Jewel/ui symbols the
// nodes still reference.
// One engine file is patched on the way in. ActionLayout.parse races its 9 parsers with
// async(Dispatchers.Default) inside IntelliJ's runBlockingCancellable, and parsers recurse into it:
//  1. runBlockingCancellable throws on any thread without an IntelliJ job context; headless, the
//     Default workers never have one (inside the IDE, IntelliJ's coroutines fork propagates it).
//  2. With plain runBlocking it deadlocks instead: every nesting level parks a Default worker in a
//     blocking wait, and GuessGame nests deeper than the 4 workers of a 4-core machine.
// The patch runs the race on the calling thread (runBlocking + plain async): same results, no
// threads. M2's engine module should drop the blocking race for real.
val patchedEngine = layout.buildDirectory.dir("patched-engine")
val patchEngine by tasks.registering(Copy::class) {
    from("../../plugin/src/main/kotlin") { include("com/genovich/visualide/actions/ActionLayout.kt") }
    into(patchedEngine)
    outputs.upToDateWhen { false } // the filter below is not a tracked input
    filter { line ->
        line.replace("import com.intellij.openapi.progress.runBlockingCancellable", "import kotlinx.coroutines.runBlocking")
            .replace("runBlockingCancellable {", "runBlocking {")
            .replace("async(Dispatchers.Default)", "async")
    }
}

sourceSets.main {
    kotlin.srcDir("../../plugin/src/main/kotlin")
    kotlin.srcDir(patchEngine)
    kotlin.exclude { it.path == "com/genovich/visualide/actions/ActionLayout.kt" && "patched-engine" !in it.file.path }
    kotlin.exclude(
        "com/genovich/visualide/analysis/KotlinAnalysis.kt",
        "com/genovich/visualide/toolWindow/**",
        "com/genovich/visualide/ui/**",
        "com/genovich/visualide/ComposeIcons.kt",
    )
}

dependencies {
    implementation("org.jetbrains.kotlin:kotlin-analysis-api:2.5.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    // The nodes still carry @Composable Render(): they only compile with Compose on the classpath.
    implementation("org.jetbrains.compose.runtime:runtime-desktop:1.9.3")
    implementation("org.jetbrains.compose.foundation:foundation-desktop:1.9.3")
    implementation("org.jetbrains.compose.ui:ui-desktop:1.9.3")
}

application {
    mainClass.set("spike.MainKt")
}

// Spike measurement: what the headless engine drags in at runtime.
tasks.register("printRuntimeClasspath") {
    val cp = sourceSets.main.get().runtimeClasspath
    doLast { cp.files.filter { it.isFile }.sortedByDescending { it.length() }.forEach { println("${it.length() / 1024} KB  ${it.name}") } }
}
