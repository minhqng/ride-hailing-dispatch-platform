import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.google.services) apply false
}

// google-services.json is intentionally untracked. Apply the plugin only when
// the local Firebase config exists so a clean clone still builds without it.
if (file("google-services.json").exists()) {
    apply(plugin = "com.google.gms.google-services")
}

// Release signing credentials live in android/keystore.properties, which is
// untracked (see docs/RELEASE-BUILD.md). The file is optional so debug builds
// still work on a clean clone; without it, release output stays unsigned.
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.isFile) {
        keystorePropertiesFile.inputStream().use { load(it) }
    }
}
val releaseSigningKeys = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
val hasReleaseSigning = keystorePropertiesFile.isFile &&
    releaseSigningKeys.all { !keystoreProperties.getProperty(it).isNullOrBlank() }

if (keystorePropertiesFile.isFile && !hasReleaseSigning) {
    logger.warn(
        "android/keystore.properties is incomplete (need ${releaseSigningKeys.joinToString()}); " +
            "release APK/AAB will be unsigned."
    )
} else if (!keystorePropertiesFile.isFile) {
    logger.warn(
        "android/keystore.properties not found; debug builds are unaffected, " +
            "but release APK/AAB will be unsigned. See docs/RELEASE-BUILD.md."
    )
}

android {
    // Pre-release placeholder. May change before external publishing.
    namespace = "dev.ridehailing.mobile"
    // compileSdk 37 is REQUIRED by Compose 1.12.1 artifacts (via BOM 2026.09.00:
    // animation/foundation/material/runtime-saveable/ui all declare
    // compileSdk >= 37 in AAR metadata). targetSdk stays 36: the canonical
    // Mobile baseline remains Android 16 / API 36 runtime behavior.
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.ridehailing.mobile"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "1.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Development-only identity demo password. Not a production credential;
        // override with -PidentityDemoPassword=<local> or an untracked gradle property.
        buildConfigField(
            "String",
            "IDENTITY_DEMO_PASSWORD",
            "\"${project.findProperty("identityDemoPassword") ?: "ride-demo-local"}\""
        )
        // Physical-device builds override these with -PgatewayBaseUrl=... and
        // -PidentityBaseUrl=... (for example http://127.0.0.1:8080/ with
        // `adb reverse`, or the workstation LAN address). Emulator defaults
        // keep the 10.0.2.2 host alias.
        buildConfigField(
            "String",
            "GATEWAY_BASE_URL",
            "\"${project.findProperty("gatewayBaseUrl") ?: "http://10.0.2.2:8080/"}\""
        )
        buildConfigField(
            "String",
            "IDENTITY_BASE_URL",
            "\"${project.findProperty("identityBaseUrl") ?: "http://10.0.2.2:8081/"}\""
        )
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                // storeFile may be absolute or relative to the android/ root.
                // Use forward slashes in keystore.properties (Java properties
                // treats backslashes as escapes).
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // Zero-cost sideload pilot: R8/minification and resource shrinking
            // are intentionally deferred. Re-enable the AGP 9 optimization DSL
            // (and remove the legacy flags below) before store submission.
            isMinifyEnabled = false
            isShrinkResources = false
            optimization {
                enable = false
            }
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        aidl = false
        buildConfig = true
        shaders = false
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":presentation"))
    implementation(project(":data"))
    implementation(project(":domain"))

    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)
    implementation(libs.kotlinx.coroutines.play.services)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.androidx.datastore.preferences)

    androidTestImplementation(composeBom)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
