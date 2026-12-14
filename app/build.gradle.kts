plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystorePropertiesFile = rootProject.file("app/debug.keystore")
require(keystorePropertiesFile.exists()) {
    "app/debug.keystore is missing. This is a committed development-only " +
        "signing key. It must never sign a release build."
}

android {
    namespace = "com.hooker"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.hooker"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }
    signingConfigs {
        create("debugPermanent") {
            storeFile = keystorePropertiesFile
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("debugPermanent")
        }
        // Release intentionally has no signingConfig.
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
