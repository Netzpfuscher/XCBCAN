plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "org.netzpfuscher.xcb_can"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "org.netzpfuscher.xcb_can"
        minSdk = 28
        // The target head unit runs Android 12L (API 32). Keeping the target
        // there avoids enabling newer platform behaviour the vehicle image
        // does not implement while still compiling against the current SDK.
        targetSdk = 36
        versionCode = 7
        versionName = "0.2.3-native"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            // The initial delivery is a sideloaded developer build on a single
            // head unit. Replace this with a private release key before
            // distributing the app.
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = false
            optimization {
                enable = false
            }
        }
    }
    buildFeatures {
        compose = true
    }
    lint {
        // This is a sideloaded automotive developer app. API 32 is the target
        // head-unit baseline; Play Store target-level rules do not apply.
        disable += "ExpiredTargetSdkVersion"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    splits {
        abi {
            // The OpenR Link is arm64-v8a. The default build keeps the small
            // Compose native helper available for the x86_64 emulator; use
            // -PxcbArm64Only=true for the arm64-only car APK.
            isEnable = providers.gradleProperty("xcbArm64Only").orNull == "true"
            reset()
            include("arm64-v8a")
            isUniversalApk = false
        }
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
    // Android's org.json is a stub in local JVM tests; use the real
    // implementation so the LayoutStore persistence tests exercise the same
    // JSON shape as the app.
    testImplementation("org.json:json:20240303")
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
