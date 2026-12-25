plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// One place for the repo name: the QR code and share link point at the latest GitHub Release.
val repoOwner = "gnotesamsung7-hue"
val repoName = "fpv-motion-sim"

// Optional fixed signing key from GitHub Secrets (see README). Without it the APK still builds,
// but each CI build gets a new debug key, so the old app must be uninstalled before updating.
val ciKeystore: String? = System.getenv("KEYSTORE_FILE")

android {
    namespace = "com.markdave.fpvsim"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.markdave.fpvsim"
        minSdk = 26
        targetSdk = 34
        versionCode = 22
        versionName = "2.11.0"
        buildConfigField("String", "DOWNLOAD_URL",
            "\"https://github.com/$repoOwner/$repoName/releases/latest/download/$repoName.apk\"")
        buildConfigField("String", "REPO_URL", "\"https://github.com/$repoOwner/$repoName\"")
    }

    signingConfigs {
        create("ci") {
            if (ciKeystore != null) {
                storeFile = file(ciKeystore)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        getByName("debug") {
            if (ciKeystore != null) signingConfig = signingConfigs.getByName("ci")
        }
        getByName("release") {
            isMinifyEnabled = false
            if (ciKeystore != null) signingConfig = signingConfigs.getByName("ci")
        }
    }

    buildFeatures { buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.google.zxing:core:3.5.3")
}
