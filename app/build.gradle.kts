plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// CI sets these when you add your own signing key as repo secrets (see README).
// Without them the build uses the old shared debug.keystore, so it installs over the previous app.
val ownKey: String? = System.getenv("SIGNING_KEYSTORE")?.takeIf { it.isNotBlank() }

android {
    namespace = "com.claudebridge"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.claudebridge"
        minSdk = 30
        targetSdk = 34
        versionCode = 5
        versionName = "3.1.0"
    }

    signingConfigs {
        create("app") {
            if (ownKey != null) {
                storeFile = file(ownKey)
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
            } else {
                storeFile = file("debug.keystore")
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        debug { signingConfig = signingConfigs.getByName("app") }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("app")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation("org.nanohttpd:nanohttpd:2.3.1")
    testImplementation("junit:junit:4.13.2")
}
