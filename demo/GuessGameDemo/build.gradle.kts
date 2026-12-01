plugins {
    kotlin("jvm") version "2.2.21"
}

repositories {
    mavenCentral()
}

kotlin {
    jvmToolchain(21)
}

// @Node/@Diagram aren't published yet: compile them from the repo's annotations module.
sourceSets.main {
    kotlin.srcDir("../../annotations/src/main/kotlin")
}

// The real, published library the generated code targets.
val componentsVersion = "0.2.0"

dependencies {
    implementation("com.genovich.components:action:$componentsVersion")
    implementation("com.genovich.components:uistate:$componentsVersion")
    implementation("com.genovich.components:combine:$componentsVersion")
    implementation("com.genovich.components:update-loop:$componentsVersion")
    implementation("com.genovich.components:one-of:$componentsVersion")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")

    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}
