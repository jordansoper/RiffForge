plugins {
    alias(libs.plugins.android.application) // AGP 9 compiles Kotlin itself
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.riffforge"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "com.riffforge"
        minSdk = 29 // clear of the Android 8.0 AAudio bugs, so forcing AAudio is safe
        targetSdk = 37
        versionCode = providers.gradleProperty("riffforge.build").get().toInt()
        versionName = providers.gradleProperty("riffforge.version").get()

        externalNativeBuild {
            // Oboe's prefab package links the shared C++ runtime.
            cmake { arguments += "-DANDROID_STL=c++_shared" }
        }
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") } // device + emulator
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    androidResources { noCompress += "pack" } // already FLAC, and mapped straight from the APK

    buildFeatures {
        compose = true
        prefab = true
    }

    testOptions { unitTests.isIncludeAndroidResources = true } // the screens are tested on the JVM

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.oboe)
    implementation(libs.serialization.json)
    testImplementation(libs.junit)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test)
    testImplementation(libs.robolectric)
}
