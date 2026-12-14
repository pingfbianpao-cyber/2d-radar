plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.liz.radar"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.liz.radar"
        minSdk = 26
        targetSdk = 34
        versionCode = 4
        versionName = "1.2"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // FileProvider only (log sharing); everything else is framework Views.
    implementation("androidx.core:core:1.13.1")
}
