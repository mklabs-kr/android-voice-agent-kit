import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The rules of a turn in plain Kotlin: no Android, so they run and are tested on any computer (./gradlew :core:test).
plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
