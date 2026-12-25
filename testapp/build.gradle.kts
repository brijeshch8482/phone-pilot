import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// A small shop for tools/emulator_test.py, with a button that its app has protected. Not part of Phone Pilot.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "dev.phonepilot.testapp"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.phonepilot.testapp"
        minSdk = 34 // The first version with protected views.
        targetSdk = 34
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}
