import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    api(libs.serialization.json)
    api(libs.coroutines.core)
    testImplementation(libs.junit)
}

// Prints the classpath that bridge/test_bridge.py needs to start the simulated phone.
tasks.register("printTestClasspath") {
    val classpath = sourceSets["test"].runtimeClasspath
    dependsOn(classpath)
    doLast { println(classpath.asPath) }
}
