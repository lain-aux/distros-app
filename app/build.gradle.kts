plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "dev.auroxion.distros"
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        applicationId = "dev.auroxion.distros"
        minSdk = 31
        targetSdk = 36
        // Every build has to be a different version, or an install can silently stay
        // the old one: a package with the same versionCode and versionName is treated
        // as the same app, and a stale install survives several releases unnoticed.
        // Minutes since the epoch are monotonic, so each build is newer than the last.
        val buildMinutes = (System.currentTimeMillis() / 60_000L).toInt()
        versionCode = buildMinutes
        versionName = "1.0." + buildMinutes
        // The VirGL server shipped here is arm64. Nothing else has one, so no
        // other ABI is claimed.
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        // The key every build delivered so far is signed with, kept in the repo
        // because a runner has to produce an APK that installs over the one on his
        // phone. It is the standard Android debug key, its password is the
        // well-known "android", and it is not a secret: what it buys is an upgrade
        // that does not require uninstalling the app first.
        create("shared") {
            storeFile = rootProject.file("ci/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
            // v1 as well as v2. AGP leaves v1 off when minSdk >= 24, which makes the
            // APK v2-only; a v2-only APK is what a phone rejected with "SHA-256 digest
            // of contents did not verify" after its download or installer had changed
            // the file, because there is no second scheme to fall back to. A v1
            // signature hashes each entry's uncompressed content, so it survives a
            // re-compressing installer. Both cost a few hundred kilobytes.
            enableV1Signing = true
            enableV2Signing = true
        }
    }

    buildTypes {
        debug {
            // Plain debug build: R8 needs more than one 120-second build window on
            // this machine, so the APK is delivered in parts instead. A release
            // build can shrink it when a longer window is available.
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // Signed with the key the delivered builds use, so the release APK
            // installs over the debug one he already has, whether it was built here
            // or on a runner. Nothing here is published to a store.
            signingConfig = signingConfigs.getByName("shared")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "r8-debug.pro",
                "proguard-release.pro",
            )
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        // The VirGL server ships as a native library so it lands in the app's lib
        // directory as a real, executable file: a file in the data directory cannot
        // be executed on current Android. Extracted, not mapped from the APK, or
        // there would be no path to run.
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    // No debug tooling: it triples the APK and this build is for testing on the phone.
}
