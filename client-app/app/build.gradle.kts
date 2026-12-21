plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.vijendra.client"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.vijendra.client"
        minSdk = 29
        targetSdk = 35
        versionCode = 6
        versionName = "1.2.0"
    }

    // The active server supplies the UI and its assets over the same authenticated origin.
    sourceSets.getByName("main").assets.setSrcDirs(emptyList<String>())

    buildTypes {
        // Private, sideloaded updates must keep the certificate of the installed builds.
        create("home") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            matchingFallbacks += listOf("release")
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
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
}
