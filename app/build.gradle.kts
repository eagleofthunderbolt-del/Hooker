plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val hookerCommit = providers.gradleProperty("hookerCommit").orElse("unknown").get()

android {
    namespace = "com.hooker"
    compileSdk = 35
    buildFeatures {
        buildConfig = true
    }
    defaultConfig {
        applicationId = "com.hooker"
        minSdk = 26
        targetSdk = 35
        versionCode = providers.gradleProperty("versionCode").orNull?.toInt() ?: 1
        versionName = "0.1.0"
        buildConfigField("String", "GIT_COMMIT", "\"$hookerCommit\"")
        buildConfigField("boolean", "DIAGNOSTIC_ONLY", "true")
        buildConfigField("boolean", "SEND_ENABLED", "false")
    }
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("debug")
        }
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
