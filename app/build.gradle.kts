plugins {
    id("com.android.application")
    id("com.chaquo.python")
}

android {
    namespace = "ai.agentzero.a0lite"
    compileSdk = 36

    defaultConfig {
        applicationId = "ai.agentzero.a0lite"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.10.0"
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

chaquopy {
    defaultConfig {
        version = "3.13"
    }
}
