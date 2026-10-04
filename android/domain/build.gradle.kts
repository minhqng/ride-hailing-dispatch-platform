plugins {
    alias(libs.plugins.kotlin.jvm)
}

// :domain is pure Kotlin/JVM. It MUST NOT depend on the Android SDK, Compose,
// maps, FCM, HTTP clients, databases, or DI frameworks (ARCH-RH-001).

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
