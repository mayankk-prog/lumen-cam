plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.sachin.lumina"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.sachin.lumina"
        minSdk = 26
        targetSdk = 35
        // CI run number -> every build is a valid "update" over the previous one
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toIntOrNull() ?: 1
        versionName = "1.${System.getenv("GITHUB_RUN_NUMBER") ?: "0"}"
    }

    // Fixed key so every CI build can be installed over the previous one.
    signingConfigs {
        create("lumina") {
            storeFile = file("lumina.jks")
            storePassword = "luminacam"
            keyAlias = "lumina"
            keyPassword = "luminacam"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("lumina")
        }
        debug {
            signingConfig = signingConfigs.getByName("lumina")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    val camerax = "1.4.1"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    implementation("androidx.camera:camera-video:$camerax")
    implementation("androidx.camera:camera-extensions:$camerax")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-ktx:1.9.3")

    // On-device person segmentation for Portrait mode (model is bundled, works offline)
    implementation("com.google.mlkit:segmentation-selfie:16.0.0-beta6")
    // Generic subject cut-out (objects, pets, food, plants...) for DSLR-style background blur on non-person shots.
    // The model is fetched once by Google Play services (the manifest asks for it at install time).
    implementation("com.google.android.gms:play-services-mlkit-subject-segmentation:16.0.0-beta1")
    implementation("com.google.android.gms:play-services-tasks:18.2.0")
}
