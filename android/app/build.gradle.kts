plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.orbit"
    compileSdk = 36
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
    // Compress native libraries in the APK (the map engine's are big): a
    // much smaller download, unpacked once at install.
    packaging { jniLibs { useLegacyPackaging = true } }
    // The map engine reads its data files (styles, fonts, classificator) straight
    // out of the APK and can't read zip-compressed entries.
    androidResources {
        noCompress += listOf("txt", "bin", "html", "png", "json", "mwm", "ttf", "sdf", "ui", "config", "csv", "spv", "obj")
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        // The map engine (CoMaps SDK) uses java.time on old Android versions.
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    // UniFFI's generated Kotlin talks to liborbit_core.so through JNA.
    implementation("net.java.dev.jna:jna:5.15.0@aar")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.ui:ui")
    // Offline OpenStreetMap engine: the CoMaps Android SDK (Apache-2.0), built
    // by comaps/build-sdk.sh and fetched by CI into app/libs. Its own
    // dependencies are listed here because a local .aar doesn't carry them.
    implementation(files("libs/comaps-sdk.aar"))
    implementation("androidx.core:core:1.17.0")
    implementation("androidx.media:media:1.7.1")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.fragment:fragment:1.8.9")
    implementation("androidx.annotation:annotation:1.11.0")
    implementation("androidx.customview:customview:1.2.0")
    implementation("androidx.preference:preference:1.2.1")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("androidx.documentfile:documentfile:1.1.0")
    implementation("androidx.lifecycle:lifecycle-process:2.9.4")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    implementation("com.google.zxing:core:3.5.3")
}
