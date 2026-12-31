plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.wristplayer.phone"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        // The phone and watch apps must share an applicationId and signing key,
        // otherwise Google Play services will not let them talk to each other.
        applicationId = "com.wristplayer.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 3
        versionName = "2.1"
    }
    signingConfigs {
        create("shared") {
            storeFile = rootProject.file("signing.jks")
            storePassword = "wristplayer"
            keyAlias = "wristplayer"
            keyPassword = "wristplayer"
        }
    }
    buildTypes {
        // signing.jks is private and not in the repository. Without it, use this computer's debug key.
        val key = signingConfigs[if (rootProject.file("signing.jks").exists()) "shared" else "debug"]
        debug { signingConfig = key }
        release {
            signingConfig = key
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":protocol"))
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("com.google.android.gms:play-services-wearable:20.0.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
}
