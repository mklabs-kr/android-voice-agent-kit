import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The Android pieces as they run in the app: the microphone loop, the end-of-turn model, the recognizer, the voices, the call's sound.
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "woorung.call.android"
    compileSdk = 36

    defaultConfig {
        minSdk = 29
    }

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
    api(project(":core"))
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0") // Silero VAD, smart-turn and Supertonic run on the phone (MIT)
    testImplementation("junit:junit:4.13.2")
}
