plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.meir.oneplusilweather"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.meir.oneplusilweather"
        minSdk = 29
        targetSdk = 34
        versionCode = 4
        versionName = "2.2-IMS"
    }

    signingConfigs {
        create("fixed") {
            storeFile = file("module.jks")
            storePassword = "OnePlusILWeather2026"
            keyAlias = "oneplusilweather"
            keyPassword = "OnePlusILWeather2026"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("fixed")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("fixed")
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
    compileOnly("de.robv.android.xposed:api:82")
}
