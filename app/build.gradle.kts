plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.sohail.ultron"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.sohail.ultron"
        minSdk = 26
        targetSdk = 34
        versionCode = 4
        versionName = "1.3"
        // Ultron = paid only (Claude API). FREE stays false so the old free-brain code paths never run.
        buildConfigField("boolean", "FREE", "false")
        manifestPlaceholders["appLabel"] = "Ultron"
        // Phones only: keeps the APK smaller (offline wake-word library has native code).
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    // A fixed debug key, so new builds install over the old one and keep settings and permissions.
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        abortOnError = false
    }

    androidResources {
        noCompress += "task"
    }
}

dependencies {
    // Offline speech recognition for the "Jarvis" wake word (no internet, no beep).
    implementation("com.alphacephei:vosk-android:0.3.47@aar")
    implementation("net.java.dev.jna:jna:5.13.0@aar")
    // On-phone video editing (trim, crop, speed, colour, burned-in captions) with Android's own video engine.
    implementation("androidx.media3:media3-transformer:1.4.1")
    implementation("androidx.media3:media3-effect:1.4.1")
    implementation("androidx.media3:media3-common:1.4.1")
    // Haath mode: hand tracking from the front camera (model downloaded at build time)
    implementation("com.google.mediapipe:tasks-vision:0.10.14")
    // Saathi's offline brain: small AI model on the phone (model file downloaded separately, not in the APK)
    implementation("com.google.mediapipe:tasks-genai:0.10.27")
}
