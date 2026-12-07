plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.mobilemoe.chat"
    compileSdk = 35

    signingConfigs {
        getByName("debug") {
            // A fixed, throw-away key committed to the repo: every CI build is signed identically, so a
            // new APK installs as an in-place update (chats are kept). Never publish with this key.
            storeFile = rootProject.file("keystore/mobilemoe-ci.jks")
            storePassword = "mobilemoe"
            keyAlias = "mobilemoe"
            keyPassword = "mobilemoe"
        }
    }

    defaultConfig {
        applicationId = "app.mobilemoe.chat"
        minSdk = 26            // the bundled llama_main was built against API 26+
        targetSdk = 34
        versionCode = providers.gradleProperty("moe.versionCode").orNull?.toInt() ?: 1
        versionName = providers.gradleProperty("moe.versionName").orNull ?: "1.0.0"

        // llama_main is an arm64-v8a executable; no other ABI can run it.
        ndk { abiFilters += "arm64-v8a" }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // CI signs the unsigned APK only after its release key checks.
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
    }

    packaging {
        jniLibs {
            // IMPORTANT: llama_main is launched as a child process from
            // applicationInfo.nativeLibraryDir. That directory only exists on disk
            // (and is only executable) when native libs are extracted at install time.
            useLegacyPackaging = true
            // The binary is already stripped; do not let AGP touch it.
            keepDebugSymbols += "**/libllama_main.so"
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.webkit:webkit:1.12.1")
    // Bundled on-device Chinese and Latin OCR for images and PDF pages.
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")

    testImplementation("junit:junit:4.13.2")
}
