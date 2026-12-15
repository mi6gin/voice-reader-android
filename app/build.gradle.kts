plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "ru.voicereader.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "ru.voicereader.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 11
        versionName = "2.5"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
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

    androidResources {
        // Не сжимать файлы моделей и словарей (нужно для mmap/openFd)
        noCompress += listOf("ptl", "pte", "bin")
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            pickFirsts += listOf(
                "**/libc++_shared.so",
                "**/libfbjni.so"
            )
        }
    }
}

dependencies {
    // Silero v5.5 RU оффлайн-движок (PyTorch Lite + ExecuTorch XNNPACK)
    implementation("org.pytorch:pytorch_android_lite:2.1.0") {
        exclude(group = "com.facebook.fbjni", module = "fbjni-java-only")
    }
    implementation("org.pytorch:executorch-android:1.5.1")
    implementation("com.facebook.soloader:soloader:0.10.5")

    // AndroidX & Compose
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.media:media:1.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Парсеры книг (EPUB/HTML и PDF)
    implementation("org.jsoup:jsoup:1.18.3")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")

    // Модульные тесты (JVM)
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
