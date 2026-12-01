// `@Node`/`@Diagram` (design.md §2.4), the only declarations generated code needs that the
// published `com.genovich.components` 0.2.0 library doesn't have yet. They live here until they ship
// as their own artifact; the package already matches, so generated code won't change when they do.
plugins {
    alias(libs.plugins.kotlinJvm)
}

group = "com.genovich.components"
version = "0.1.0-SNAPSHOT"

kotlin {
    jvmToolchain(21)
}

dependencies {
    // gradle.properties turns off the automatic stdlib dependency (the plugin gets it from the IDE)
    compileOnly(kotlin("stdlib"))
}
