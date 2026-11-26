plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.google.services) apply false
}

// The bundled host listener can lose concurrently completed test results.
// Pin the fixed engine/listener together; neither belongs to the APK runtime.
val androidTestEngineVersion = libs.versions.androidTestEngine.get()
allprojects {
    configurations.configureEach {
        resolutionStrategy.force(
            "com.android.tools.androidtest:android-test-engine:$androidTestEngineVersion",
            "com.android.tools.androidtest:android-test-engine-result-listener:$androidTestEngineVersion",
        )
    }
}
