// Copyright 2026 The OpenDex Authors
// SPDX-License-Identifier: Apache-2.0
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.vertil.opendex"
    compileSdk = 36
    // NDK pineado: reproducibilidad del build nativo (pty.c + preload.c).
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "com.vertil.opendex"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "0.1.1"
    }

    buildTypes {
        release {
            // Sin minify en el esqueleto: menos superficie de sorpresas al primer build.
            isMinifyEnabled = false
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
        // El Stub de ILinuxSession se genera desde el AIDL.
        aidl = true
        compose = true
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    testOptions {
        unitTests {
            // Los tests JVM usan fakes del AIDL: las clases android.* existen como stubs.
            isReturnDefaultValues = true
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")

    // Shizuku: dependencia de runtime (Apache 2.0). NO se empaqueta su APK.
    // api: cliente; provider: ShizukuProvider del manifest (recepción del binder).
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    testImplementation("junit:junit:4.13.2")
}
