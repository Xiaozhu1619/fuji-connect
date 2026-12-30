plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    sourceSets.getByName("main").assets.srcDir(rootProject.file("themes"))
    namespace = "com.fujixfer.app"
    compileSdk = 36 // Media3 1.10 asks for 36; targetSdk stays 35 (no behaviour change)
    // Both languages are available without network access, including on older Android versions.
    bundle { language { enableSplit = false } }

    defaultConfig {
        applicationId = "com.fujisuper.transfer"
        minSdk = 29
        targetSdk = 35
        versionCode = 82
        versionName = "1.3.0"
        // Only the phone's ABI: MapLibre and the FFmpeg of NextLib ship native code for 4 ABIs each.
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    // Use the project keystore when available locally or through Android signing
    // environment variables. Public clones and CI otherwise use Gradle's normal
    // debug keystore, so no private key has to be committed.
    signingConfigs {
        getByName("debug") {
            val keyFile = System.getenv("ANDROID_KEYSTORE")?.takeIf { it.isNotBlank() }?.let(::file)
                ?: rootProject.file("../fujisuper.jks")
            if (keyFile.isFile) {
                storeFile = keyFile
                storePassword = System.getenv("ANDROID_STORE_PASS") ?: "android"
                keyAlias = System.getenv("ANDROID_KEY_ALIAS") ?: "fujisuper"
                keyPassword = System.getenv("ANDROID_KEY_PASS") ?: "android"
            }
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    buildFeatures {
        compose = true
    }
    // The languages offered in Android 13+'s per-app language settings, from the values-* folders
    // (res/resources.properties says the folder without a qualifier is English)
    androidResources {
        generateLocaleConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// Kotlin 2.2 (MapLibre 13 is built with it): kotlinOptions {} is no longer accepted, compilerOptions replaces it
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core"))
    implementation("androidx.exifinterface:exifinterface:1.3.6")
    // Map of the photos: MapLibre with OpenFreeMap (OpenStreetMap data, no API key). The only external library.
    implementation("org.maplibre.gl:android-sdk:13.6.1")
    // Video player: Media3 ExoPlayer reads MOV + 24-bit LPCM; the phone's hardware decoder is tried first, and
    // NextLib's FFmpeg decodes in software what the hardware refuses (H.265 4:2:2 10-bit of the X-M5).
    // NextLib's version is "<media3>-<nextlib>": the two must move together. NextLib is GPL-3.0.
    // 1.11.0-0.15.0 fixed the green/wrong colours of FFmpeg playback (10-bit and 4:2:2 frames, NextLib PR #199).
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-ui:1.11.1")
    implementation("io.github.anilbeesetti:nextlib-media3ext:1.11.1-0.16.0")
    // Jetpack Compose: introduced one screen at a time (the download screen first). The rest is still Views.
    // The BOM fixes the version of every androidx.compose library; MainActivity is a ComponentActivity because
    // ComposeView needs the lifecycle and saved-state owners that a plain Activity does not provide.
    implementation(platform("androidx.compose:compose-bom:2025.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
}
