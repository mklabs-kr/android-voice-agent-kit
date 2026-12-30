import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// One screen that wires the kit into a call: an echo by default, or the OpenAI-compatible server you point it at.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "woorung.call.demo"
    compileSdk = 36

    defaultConfig {
        applicationId = "woorung.call.demo"
        minSdk = 29
        targetSdk = 36
        versionCode = 3
        versionName = "0.1.0"
        ndk { abiFilters += listOf("arm64-v8a") } // onnxruntime brings native code for every kind of chip; phones are arm64
    }

    // the native libraries are stored compressed, which keeps the APK near 25 MB
    packaging { jniLibs { useLegacyPackaging = true } }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":android"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303") // the real JSON classes for the tests on this computer (the phone has its own)
}
