import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// All of these are supplied by CI (see .github/workflows/android.yml).
fun prop(name: String): String? = (findProperty(name) as String?)?.takeIf { it.isNotBlank() }

val useCcache = prop("jarvis.ccache") == "true"
val jarvisVersionCode = prop("jarvis.versionCode")?.toIntOrNull() ?: 1
val jarvisVersionName = prop("jarvis.versionName") ?: "1.0-dev"
val keystorePath: String? = System.getenv("JARVIS_KEYSTORE")?.takeIf { file(it).exists() }

android {
    namespace = "com.jarvis.assistant"
    compileSdk = 36
    ndkVersion = prop("jarvis.ndkVersion") ?: "29.0.14206865"

    defaultConfig {
        applicationId = "com.jarvis.assistant"
        minSdk = 29
        targetSdk = 36
        versionCode = jarvisVersionCode
        versionName = jarvisVersionName

        ndk {
            // arm64-v8a for phones; CI's emulator smoke test builds x86_64 with -Pjarvis.abis=x86_64.
            abiFilters += (prop("jarvis.abis") ?: "arm64-v8a").split(",").map { it.trim() }
        }

        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DANDROID_STL=c++_static",
                    "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON",
                    // AGP defaults release to RelWithDebInfo (-O2 -g); we want -O3, symbols are stripped anyway.
                    "-DCMAKE_BUILD_TYPE=Release",
                )
                if (useCcache) {
                    arguments += listOf(
                        "-DCMAKE_C_COMPILER_LAUNCHER=ccache",
                        "-DCMAKE_CXX_COMPILER_LAUNCHER=ccache",
                    )
                }
            }
        }
    }

    signingConfigs {
        if (keystorePath != null) {
            create("jarvis") {
                storeFile = file(keystorePath)
                storeType = "pkcs12"
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // Debug-style key: personal sideloading only.
            signingConfig = if (keystorePath != null) {
                signingConfigs.getByName("jarvis")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.5"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }

    packaging {
        jniLibs {
            // Store .so files uncompressed + 16 KB aligned (required for 16 KB page devices).
            useLegacyPackaging = false
        }
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

tasks.withType<Test>().configureEach {
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    // sherpa-onnx prebuilt AAR (onnxruntime statically linked), fetched by scripts/fetch_deps.sh.
    implementation(files("libs/sherpa-onnx.aar"))

    testImplementation("junit:junit:4.13.2")
}
