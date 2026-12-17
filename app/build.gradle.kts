import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val keys = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

// Phones use arm64. For a desktop emulator: gradlew assembleRelease -Px86
val emulator = project.hasProperty("x86")

android {
    namespace = "app.torrent.client"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "app.torrent.client"
        minSdk = 31
        targetSdk = 36
        versionCode = 4
        versionName = "1.3"
        ndk { abiFilters += if (emulator) "x86_64" else "arm64-v8a" }
    }
    signingConfigs {
        if (keys.containsKey("storeFile")) create("release") {
            storeFile = rootProject.file(keys.getProperty("storeFile"))
            storePassword = keys.getProperty("password")
            keyAlias = keys.getProperty("alias")
            keyPassword = keys.getProperty("password")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
}

dependencies {
    implementation("org.libtorrent4j:libtorrent4j:2.1.0-39")
    if (emulator) implementation("org.libtorrent4j:libtorrent4j-android-x86_64:2.1.0-39")
    else implementation("org.libtorrent4j:libtorrent4j-android-arm64:2.1.0-39")
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
}
