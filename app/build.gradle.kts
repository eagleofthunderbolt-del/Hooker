plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val isCiBuild = System.getenv("CI") == "true"
val isCiSigningBuild = isCiBuild && gradle.startParameter.taskNames.any { taskName ->
    when (taskName.substringAfterLast(":")) {
        "assemble", "assembleDebug", "build" -> true
        else -> false
    }
}
val signingStoreFile = System.getenv("HOOKER_SIGNING_KEYSTORE_PATH")
val signingStorePassword = System.getenv("HOOKER_SIGNING_STORE_PASSWORD")
val signingKeyAlias = System.getenv("HOOKER_SIGNING_KEY_ALIAS")
val signingKeyPassword = System.getenv("HOOKER_SIGNING_KEY_PASSWORD")

if (isCiSigningBuild) {
    val missing = buildList {
        if (signingStoreFile.isNullOrBlank() || !file(signingStoreFile).isFile) {
            add("HOOKER_SIGNING_KEYSTORE_PATH (prepared keystore file)")
        }
        if (signingStorePassword.isNullOrBlank()) add("HOOKER_SIGNING_STORE_PASSWORD")
        if (signingKeyAlias.isNullOrBlank()) add("HOOKER_SIGNING_KEY_ALIAS")
        if (signingKeyPassword.isNullOrBlank()) add("HOOKER_SIGNING_KEY_PASSWORD")
    }
    if (missing.isNotEmpty()) {
        throw GradleException(
            "Persistent APK signing is required for CI APK builds. Missing: ${missing.joinToString()}. " +
                "Configure the repository Actions secrets and prepare the keystore before running the build."
        )
    }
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
        if (isCiSigningBuild) {
            create("persistent") {
                storeFile = file(checkNotNull(signingStoreFile))
                storePassword = checkNotNull(signingStorePassword)
                keyAlias = checkNotNull(signingKeyAlias)
                keyPassword = checkNotNull(signingKeyPassword)
            }
        }
    }
    buildTypes {
        getByName("debug") {
            if (isCiSigningBuild) {
                signingConfig = signingConfigs.getByName("persistent")
            }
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
