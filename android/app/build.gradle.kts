import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

// Persistent release keystore (../keystore/) so every future version installs
// over the previous one as an update, keeping data and the Telegram login.
// Passwords live in keystore/keystore.properties, never in source control.
val keystorePropsFile = rootProject.file("../keystore/keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) keystorePropsFile.inputStream().use { load(it) }
}
val hasReleaseKey = keystorePropsFile.exists()

// Built-in Telegram api_id/api_hash for easy login (v0.5.0): supplied at
// build time from ../keystore/telegram.properties (never in source
// control), so relatives/friends only enter phone number + OTP.
val telegramPropsFile = rootProject.file("../keystore/telegram.properties")
val telegramProps = Properties().apply {
    if (telegramPropsFile.exists()) telegramPropsFile.inputStream().use { load(it) }
}

android {
    namespace = "com.prince.tgbackup"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.prince.tgbackup"
        minSdk = 29
        targetSdk = 35
        versionCode = 14
        versionName = "0.5.0"
        buildConfigField(
            "int", "TG_API_ID",
            telegramProps.getProperty("apiId", "0")
        )
        buildConfigField(
            "String", "TG_API_HASH",
            "\"" + telegramProps.getProperty("apiHash", "") + "\""
        )
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = rootProject.file(
                    "../keystore/" + keystoreProps.getProperty("storeFile")
                )
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // Small APK: R8 minification + resource shrinking.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasReleaseKey) signingConfig = signingConfigs.getByName("release")
        }
        debug {
            // Same key as release so debug builds also install as updates.
            if (hasReleaseKey) signingConfig = signingConfigs.getByName("release")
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
        buildConfig = true
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    packaging {
        // Smallest APK: compress native libraries and dex inside the APK
        // (they are extracted on install). TDLib's libtdjni.so alone is
        // ~21 MB raw, ~10 MB compressed.
        jniLibs {
            useLegacyPackaging = true
        }
        dex {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.02")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.4")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")

    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Face engine: ML Kit face detection (unbundled — model downloads via
    // Google Play Services, ~0.8 MB APK impact) + TensorFlow Lite runtime
    // for the embedding model (downloaded once on first enable, SHA-pinned).
    implementation("com.google.android.gms:play-services-mlkit-face-detection:17.1.0")
    implementation("org.tensorflow:tensorflow-lite:2.16.1")

    testImplementation("junit:junit:4.13.2")

    // TDLib (own Telegram account, up to 2 GB per file)
    implementation("io.github.tdlib-android:core:0.1.7")
}

// This build machine is memory-constrained; keep the unit-test JVM small.
tasks.withType<Test> {
    maxHeapSize = "256m"
}
