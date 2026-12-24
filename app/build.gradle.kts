plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.robi.bot"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.robi.bot"
        minSdk = 24          // Android 7.0+, Oppo F11 Pro (Android 10) aman
        targetSdk = 34
        versionCode = 1
        versionName = "0.1"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    lint { abortOnError = false }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.webkit:webkit:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Kamera + deteksi wajah on-device (gratis, tanpa internet)
    implementation("androidx.camera:camera-core:1.3.4")
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("com.google.mlkit:face-detection:16.1.6")

    // USB OTG ke Arduino Nano (CH340/FTDI/CDC)
    implementation("com.github.mik3y:usb-serial-for-android:3.8.1")

    // Server web mini: telepresence + pengawasan dari browser
    implementation("org.nanohttpd:nanohttpd:2.3.1")
}
