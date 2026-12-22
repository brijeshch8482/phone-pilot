plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.termux.view"
    compileSdk = 36
    defaultConfig { minSdk = 30 }
    // The C code in src/main/jni is built by tools/build-native.sh.
    lint { ignoreWarnings = true; abortOnError = false }
}

dependencies {
    implementation(libs.annotation)
}
