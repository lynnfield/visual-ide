plugins {
    kotlin("jvm") version "2.2.21"
    application
}

repositories {
    mavenCentral()
}

kotlin {
    jvmToolchain(21)
}

application {
    mainClass = "game.MainKt"
}

dependencies {
    val components = "0.2.0"
    implementation("com.genovich.components:action:$components")
    implementation("com.genovich.components:uistate:$components")
    implementation("com.genovich.components:combine:$components")
    implementation("com.genovich.components:update-loop:$components")
    implementation("com.genovich.components:one-of:$components")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")

    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStackTraces = false
    }
}
