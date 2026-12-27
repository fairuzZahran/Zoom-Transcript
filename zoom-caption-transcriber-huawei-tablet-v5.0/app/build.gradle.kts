plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "id.zoomtranscriber.huawei"
    compileSdk = 34

    defaultConfig {
        applicationId = "id.zoomtranscriber.huawei"
        minSdk = 26 // Kompatibel penuh dengan HarmonyOS 2/3/4 & EMUI di seluruh seri Huawei MatePad
        targetSdk = 34
        versionCode = 51
        versionName = "5.1.0-Android"

        // Hapus library native x86/x86_64 (~22 MB) yang tidak dipakai di HP Android/XOS & Tablet Huawei ARM
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    signingConfigs {
        create("release") {
            val ksPath = System.getenv("ANDROID_KEYSTORE_PATH")
            if (!ksPath.isNullOrBlank()) {
                storeFile = file(ksPath)
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            // Memungkinkan instalasi paralel debug & release tanpa bentrok database atau signature
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Gunakan release keystore dari CI/env secret bila tersedia; fallback ke debug hanya untuk dev lokal
            val releaseSign = signingConfigs.findByName("release")
            signingConfig = if (releaseSign?.storeFile?.exists() == true) {
                releaseSign
            } else {
                signingConfigs.getByName("debug")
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
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    // On-Device Bundled Text Recognition (100% berjalan di dalam APK, TIDAK butuh Google Play Services / GMS,
    // sehingga berjalan mulus di semua Tablet Huawei MatePad HarmonyOS / EMUI!)
    implementation("com.google.mlkit:text-recognition:16.0.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20231013")
}
