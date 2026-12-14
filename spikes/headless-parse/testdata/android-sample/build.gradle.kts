plugins {
    id("com.android.library") version "8.13.1"
    kotlin("android") version "2.2.21"
}

android {
    namespace = "sample"
    compileSdk = 36
    defaultConfig { minSdk = 24 }
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation("com.genovich.components:action:0.2.0")
    implementation("com.genovich.components:update-loop:0.2.0")
    implementation("com.genovich.components:one-of:0.2.0")
    // An AAR, to exercise AGP's AAR -> classes.jar transform.
    implementation("androidx.core:core-ktx:1.17.0")
}
