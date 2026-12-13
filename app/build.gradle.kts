import java.io.FileInputStream
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Single-secret signing: the workflow decodes KEYSTORE_BASE64 to signing/release.jks.
// Store/key password is fixed and known (release key you control), so one secret is enough.
val keystoreFile = rootProject.file("signing/release.jks")
val keystorePass = "byso-expose-2026"

android {
    namespace = "tt.byso.expose"
    compileSdk = 34

    defaultConfig {
        applicationId = "tt.byso.expose"
        minSdk = 24
        targetSdk = 34
        versionCode = 4
        versionName = "2.0-preview"

        // Two Shodan keys, injected from GitHub secrets at build time. App rotates key1 -> key2.
        buildConfigField("String", "SHODAN_KEY_1", "\"${System.getenv("SHODAN_KEY_1") ?: ""}\"")
        buildConfigField("String", "SHODAN_KEY_2", "\"${System.getenv("SHODAN_KEY_2") ?: ""}\"")
    }

    signingConfigs {
        create("release") {
            if (keystoreFile.exists()) {
                storeFile = keystoreFile
                storePassword = keystorePass
                keyAlias = "byso"
                keyPassword = keystorePass
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (keystoreFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.activity:activity-compose:1.9.1")
    implementation(platform("androidx.compose:compose-bom:2024.09.03"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.4")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.json:json:20240303")
}
