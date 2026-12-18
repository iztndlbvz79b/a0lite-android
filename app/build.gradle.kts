import java.io.File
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

// The fixed signing keystore, so every build installs over the last one. The keystore and
// its properties file live OUTSIDE the repo (like crash.properties): $SIGNING_PROPERTIES or
// ~/.vibe/keystores/signing.properties with storeFile (absolute), storePassword, keyAlias,
// keyPassword. Without them a build falls back to Android's default debug key - which works,
// but is machine-generated and cannot update an APK signed with the fixed key.
val signingProps = Properties().apply {
    val f = File(
        System.getenv("SIGNING_PROPERTIES")
            ?: "${System.getProperty("user.home")}/.vibe/keystores/signing.properties"
    )
    if (f.isFile) f.inputStream().use { load(it) }
}

android {
    namespace = "ai.agentzero.a0lite"
    compileSdk = 36

    defaultConfig {
        applicationId = "ai.agentzero.a0lite"
        minSdk = 26
        targetSdk = 36
        versionCode = 14
        versionName = "0.13.0"
        buildConfigField("String", "CRASH_TOKEN", "\"${crashProps.getProperty("crashToken") ?: ""}\"")
        buildConfigField("String", "CRASH_REPO", "\"${crashProps.getProperty("crashRepo") ?: ""}\"")
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    signingConfigs {
        if (!signingProps.isEmpty) {
            create("fixed") {
                val store = signingProps.getProperty("storeFile")
                    ?: throw GradleException("signing.properties has no storeFile line: add the absolute path of the keystore, or remove the file to build unsigned.")
                storeFile = File(store)
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        getByName("debug") {
            if (!signingProps.isEmpty) signingConfig = signingConfigs.getByName("fixed")
        }
        getByName("release") {
            if (!signingProps.isEmpty) signingConfig = signingConfigs.getByName("fixed")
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
