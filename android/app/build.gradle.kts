plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Release signing is optional. To sign release builds, put these four
// properties in ~/.gradle/gradle.properties (never in this repository):
//   climateLoggerReleaseStoreFile=/path/to/climate-logger-release.jks
//   climateLoggerReleaseStorePassword=...
//   climateLoggerReleaseKeyAlias=climatelogger
//   climateLoggerReleaseKeyPassword=...
val releaseStoreFile = providers.gradleProperty("climateLoggerReleaseStoreFile").orNull

android {
    namespace = "org.hbabcock.climatelogger"
    compileSdk = 37

    defaultConfig {
        applicationId = "org.hbabcock.climatelogger"
        // Android 12 (API 31) brought the "Nearby devices" Bluetooth permissions that
        // the Bluetooth setup will use.
        minSdk = 31
        targetSdk = 37
        versionCode = 1
        versionName = "0.1"
    }

    signingConfigs {
        if (releaseStoreFile != null) {
            create("release") {
                storeFile = file(releaseStoreFile)
                storePassword = providers.gradleProperty("climateLoggerReleaseStorePassword").get()
                keyAlias = providers.gradleProperty("climateLoggerReleaseKeyAlias").get()
                keyPassword = providers.gradleProperty("climateLoggerReleaseKeyPassword").get()
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (releaseStoreFile != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.work.runtime.ktx)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
}
