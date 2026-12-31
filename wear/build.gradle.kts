plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.wristplayer.wear"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        // The phone and watch apps must share an applicationId and signing key,
        // otherwise Google Play services will not let them talk to each other.
        applicationId = "com.wristplayer.app"
        minSdk = 30
        targetSdk = 36
        versionCode = 100003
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
        debug {
            signingConfig = key
            // Lets the player be tested on an emulator, which has no Bluetooth earbuds.
            buildConfigField("boolean", "ALLOW_SPEAKER", "true")
        }
        release {
            signingConfig = key
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            buildConfigField("boolean", "ALLOW_SPEAKER", "false")
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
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
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.wear.compose:compose-material3:1.7.2")
    implementation("androidx.wear.compose:compose-foundation:1.7.2")
    implementation("androidx.wear.compose:compose-navigation:1.7.2")
    implementation("androidx.media3:media3-exoplayer:1.11.2")
    implementation("androidx.media3:media3-session:1.11.2")
    implementation("androidx.media3:media3-ui:1.11.2")
}
