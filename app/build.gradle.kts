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
        versionCode = 69
        versionName = "0.20.27"
        resValue("string", "app_name", "A0 Lite")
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
        create("spike") {
            initWith(getByName("debug"))
            ndk { abiFilters += "armeabi-v7a" }
            applicationIdSuffix = ".spike"
            versionNameSuffix = "-spike"
            resValue("string", "app_name", "A0Lite Spike")
            if (!signingProps.isEmpty) signingConfig = signingConfigs.getByName("fixed")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    packaging {
        jniLibs.useLegacyPackaging = true
    }
    androidResources {
        noCompress += "gz"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        error += "NewApi"
        // Existing pre-spike Activity.onBackPressed is retained; it is unrelated to API 26 support.
        disable += "GestureBackNavigation"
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

// FileProvider (open/share/save files the agent made) is the one library the app takes:
// androidx.core, small and UI-free.
dependencies {
    implementation("androidx.core:core:1.13.1")
}

// The emoji lint: a pictograph in the app's own UI strings fails the build. The icons are
// vector drawables under res/drawable instead; the vendored a0lite core is excluded by the
// script itself (tools/emoji_lint.py), as are pure punctuation characters.
tasks.register<Exec>("emojiLint") {
    workingDir(rootDir)
    commandLine("python", "tools/emoji_lint.py", ".")
}
tasks.named("preBuild") {
    dependsOn("emojiLint")
}
