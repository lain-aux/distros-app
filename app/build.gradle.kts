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
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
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
