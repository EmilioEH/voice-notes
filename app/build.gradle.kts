plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val runNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "com.emilioeh.voicenotes"
    compileSdk = 36

    defaultConfig {
        // The second Vox Motif: installs beside the first one (com.emilioeh.voicenotes), whose signing key was lost.
        // Never change this or the signing key (.github/signing), or updates stop installing over it.
        applicationId = "com.emilioeh.voxmotif"
        minSdk = 29
        targetSdk = 35
        versionCode = runNumber
        versionName = "0.2.$runNumber"

        ndk {
            // Phones get arm64-v8a. The end-to-end tests build for the emulator's x86_64 instead
            // (./gradlew -Pe2eAbi=x86_64), and that build is never installed on a phone.
            abiFilters += (project.findProperty("e2eAbi") as String?) ?: "arm64-v8a"
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_shared", "-DCMAKE_BUILD_TYPE=Release")
            }
        }
    }

    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("VOICENOTES_KEYSTORE")
            if (keystorePath != null && file(keystorePath).exists()) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("VOICENOTES_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("VOICENOTES_KEY_ALIAS") ?: "voicenotes"
                keyPassword = System.getenv("VOICENOTES_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            val release = signingConfigs.getByName("release")
            signingConfig = if (release.storeFile != null) release else signingConfigs.getByName("debug")
        }
        debug {
            externalNativeBuild {
                cmake {
                    // Keep native code optimized in debug builds too; whisper/llama are unusably slow otherwise.
                    arguments += "-DCMAKE_BUILD_TYPE=Release"
                }
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
    buildFeatures {
        compose = true
    }
    testOptions {
        unitTests {
            // Fast checks on the build server (src/testDebug): Robolectric draws the screens and widget.
            isIncludeAndroidResources = true
            all {
                it.systemProperty("roborazzi.test.record", "true")
                it.maxHeapSize = "3g"
            }
        }
    }
    packaging {
        jniLibs {
            useLegacyPackaging = false
            // Keep function names so crash reports show where a native crash happened.
            keepDebugSymbols += "**/libvoicenotes.so"
            pickFirsts += "**/libc++_shared.so"
        }
        resources {
            // PDF reading brings BouncyCastle, whose jars each carry this file.
            excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.06.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("androidx.documentfile:documentfile:1.0.1")
    // Pulls the article out of a shared web page.
    implementation("org.jsoup:jsoup:1.21.1")
    // Reads the text of PDF files for listening.
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")

    // sherpa-onnx runs Parakeet. CI downloads the library (see .github/workflows/build.yml).
    implementation(files("libs/sherpa-onnx.aar"))
    // ONNX Runtime's Java API runs the Nemotron speaker model (see .github/get-native.sh).
    implementation(files("libs/onnxruntime-java.aar"))

    // Fast checks (debug only): draw the screens and the widget on the build server, no emulator.
    testImplementation("junit:junit:4.13.2")
    testDebugImplementation(composeBom)
    testDebugImplementation("androidx.compose.ui:ui-test-junit4")
    testDebugImplementation("androidx.test:core-ktx:1.6.1")
    testDebugImplementation("org.robolectric:robolectric:4.18.1")
    testDebugImplementation("io.github.takahirom.roborazzi:roborazzi:1.81.0")
    testDebugImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.81.0")

    // End-to-end tests on an emulator (see .github/workflows/e2e.yml).
    androidTestImplementation(composeBom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test:core-ktx:1.6.1")
    androidTestImplementation("androidx.test.ext:junit-ktx:1.2.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
