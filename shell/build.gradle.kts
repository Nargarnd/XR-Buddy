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

    // Which checks run is in lint.xml. Here also without the ones on hidden APIs: this code runs in
    // Shizuku's process as the shell user, which lifts Android's limits on them (ShellService.init).
    lint {
        lintConfig = rootProject.file("lint.xml")
        disable += listOf("PrivateApi", "BlockedPrivateApi", "SoonBlockedPrivateApi")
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
