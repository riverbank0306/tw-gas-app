plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val ghRepo = System.getenv("GITHUB_REPOSITORY")?.takeIf { it.isNotBlank() } ?: "OWNER/tw-gas-app"
val ghOwner = ghRepo.substringBefore("/").lowercase()
val ghRepoName = ghRepo.substringAfter("/")
val ghRunNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1

android {
    namespace = "com.twgas.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.twgas.app"
        minSdk = 26
        targetSdk = 34
        versionCode = ghRunNumber
        versionName = "1.0.$ghRunNumber"

        buildConfigField("String", "STATIONS_JSON_URL", "\"https://$ghOwner.github.io/$ghRepoName/stations.json\"")
        buildConfigField("String", "GITHUB_REPO", "\"$ghRepo\"")
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        create("release") {
            val ksFile = file("release.jks")
            if (ksFile.exists()) {
                storeFile = ksFile
                storePassword = System.getenv("KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() } ?: "twgas2026"
                keyAlias = System.getenv("KEY_ALIAS")?.takeIf { it.isNotBlank() } ?: "twgas"
                keyPassword = System.getenv("KEY_PASSWORD")?.takeIf { it.isNotBlank() } ?: "twgas2026"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            val ksFile = file("release.jks")
            if (ksFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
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
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jsoup:jsoup:1.17.2")
}
