plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

// phone type of the APK: arm64-v8a (64-bit, normal phones) or armeabi-v7a (old 32-bit phones)
val targetAbi: String = (project.findProperty("abi") as String?)?.takeIf { it.isNotBlank() } ?: "arm64-v8a"

android {
    namespace = "com.abrothers.cashreader"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.abrothers.cashreader"
        minSdk = 26            // Android 8.0 ... runs on every newer version (up to Android 17 and beyond)
        targetSdk = 34
        versionCode = 5
        versionName = "1.4"
        // ONE APK for ONE phone type. Default: 64-bit (arm64-v8a). For old 32-bit phones build with  -Pabi=armeabi-v7a
        ndk { abiFilters += targetAbi }
        resourceConfigurations += listOf("en")   // drop unused translations -> smaller APK
    }
    androidResources { noCompress += "wav" }   // voices stay byte-for-byte untouched
    signingConfigs {
        create("cashreader") {
            storeFile = rootProject.file("signing/cashreader.jks")
            storePassword = "cashreader123"
            keyAlias = "cashreader"
            keyPassword = "cashreader123"
        }
    }
    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("cashreader") }
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("cashreader")
        }
    }
    packaging {
        jniLibs { useLegacyPackaging = true }   // keeps native libraries compressed inside the APK
        resources { excludes += listOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/*.version", "DebugProbesKt.bin", "kotlin-tooling-metadata.json")
        }
    }
    dependenciesInfo { includeInApk = false; includeInBundle = false }
    lint { checkReleaseBuilds = false; abortOnError = false }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity:1.9.3")
    implementation("androidx.camera:camera-core:1.3.4")
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")
    // On-device text recognition (model bundled in the APK, works offline, 16 KB page-size ready)
    implementation("com.google.mlkit:text-recognition:16.0.1")
}
