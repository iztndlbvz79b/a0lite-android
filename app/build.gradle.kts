import java.util.Properties

plugins {
    id("com.android.application")
    id("com.chaquo.python")
}

// Crash reporting endpoint, from a gitignored file so no token is committed.
// A build without crash.properties simply has reporting disabled (empty token).
val crashProps = Properties().apply {
    val f = rootProject.file("crash.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "ai.agentzero.a0lite"
    compileSdk = 36

    defaultConfig {
        applicationId = "ai.agentzero.a0lite"
        minSdk = 26
        targetSdk = 36
        versionCode = 12
        versionName = "0.11.1"
        buildConfigField("String", "CRASH_TOKEN", "\"${crashProps.getProperty("crashToken") ?: ""}\"")
        buildConfigField("String", "CRASH_REPO", "\"${crashProps.getProperty("crashRepo") ?: ""}\"")
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

chaquopy {
    defaultConfig {
        version = "3.13"
        // a0lite discovers its extensions by globbing the folder on disk; serve them as
        // real files or the extension loader silently finds nothing on device.
        extractPackages("a0lite")
    }
}
