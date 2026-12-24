plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val ks = file("notistar.keystore")

android {
    namespace = "com.pechencko.notistar"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.pechencko.notistar"
        minSdk = 33
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    signingConfigs {
        if (ks.exists()) {
            create("fixed") {
                storeFile = ks
                storePassword = "android"
                keyAlias = "notistar"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (ks.exists()) signingConfigs.getByName("fixed") else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
}
