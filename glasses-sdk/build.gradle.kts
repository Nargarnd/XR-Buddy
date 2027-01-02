plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "dev.nargarnd.xrbuddy.glasses"
    ndkVersion = "27.3.13750724"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        minSdk = 35
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild { cmake { cppFlags += "-std=c++17" } }
    }

    // Native code: XR Buddy's own UVC capture, plus the JNI bridge over VITURE's libglasses when the
    // library was copied from the SDK (it is proprietary and not redistributable; see
    // docs/BUILDING.md). Without it the app drives the Beast with its own protocol (HidLink).
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // Which checks run is in lint.xml.
    lint {
        lintConfig = rootProject.file("lint.xml")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    // The factory configuration of XREAL One glasses (JSON).
    implementation(libs.kotlinx.serialization.json)
}
