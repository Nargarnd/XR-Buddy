plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "dev.nargarnd.xrbuddy.shell"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        minSdk = 35
    }

    buildFeatures {
        aidl = true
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
    implementation(libs.hiddenapibypass)
    api(libs.shizuku.api)
}
