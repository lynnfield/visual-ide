// The headless engine: the diagram model (nodes, ActionDefinition), code generation, structural
// type inference, the node palette's shape rules and the expression IR the parsers match on. Pure
// Kotlin with no dependency but the stdlib, so it runs inside the IntelliJ plugin (behind the UAST
// adapter) and outside any IDE (behind the standalone Analysis API adapter in engine-standalone/).
//
// The module boundary is what keeps it host-free: Compose, IntelliJ and UAST aren't on its
// classpath, so an import of any of them doesn't compile.
plugins {
    alias(libs.plugins.kotlinJvm)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    // kotlin.stdlib.default.dependency=false for the whole build (the IntelliJ plugin must use the
    // platform's stdlib), so the engine declares it itself, compile-only: whoever runs the engine
    // brings a stdlib (the IDE, or engine-standalone's own).
    compileOnly(libs.kotlin.stdlib)
    testImplementation(libs.kotlin.stdlib)
    testImplementation(libs.junit)
    testImplementation(libs.assertj.core)
}
