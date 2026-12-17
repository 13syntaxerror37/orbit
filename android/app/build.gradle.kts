plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.orbit"
    compileSdk = 35
    defaultConfig {
        applicationId = "app.orbit"
        minSdk = 26
        targetSdk = 35
        // CI numbers its builds, so phones can tell which one is newer.
        versionCode = System.getenv("ORBIT_VERSION_CODE")?.toIntOrNull() ?: 1
        versionName = "0.1.$versionCode"
        // Look for updates by itself: only in CI builds, which can get the
        // permanent signing key (scripts/sign-release.ps1): Android refuses an
        // update signed differently.
        buildConfigField("boolean", "UPDATES", (System.getenv("ORBIT_UPDATES") == "1").toString())
        // Set your relay's onion address here (or at runtime in settings).
        buildConfigField("String", "RELAY", "\"http://REPLACE_WITH_YOUR_RELAY.onion\"")
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }
    buildFeatures { compose = true; buildConfig = true }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    // UniFFI's generated Kotlin talks to liborbit_core.so through JNA.
    implementation("net.java.dev.jna:jna:5.15.0@aar")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.ui:ui")
    // OpenStreetMap view; tiles are fetched through Tor by OrbitTileSource.
    implementation("org.osmdroid:osmdroid-android:6.1.20")
    implementation("com.google.zxing:core:3.5.3")
}
