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

    buildTypes {
        release {
            // AGP 9.3+ optimization DSL: enables R8 code shrinking,
            // optimization, obfuscation, and optimized resource shrinking,
            // plus the built-in Android default keep rules. Debug stays
            // unoptimized. Project-specific keeps, if ever required, belong in
            // src/main/keepRules/*.keep rather than a legacy proguard file.
            optimization {
                enable = true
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
