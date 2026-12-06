plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.evgenykon.blackhole"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.evgenykon.blackhole"
        minSdk = 26
        targetSdk = 35
        versionCode = 16
        versionName = "1.4.10"
    }

    signingConfigs {
        create("release") {
            // Собирается только если передан keystore через -P (локально или в CI).
            val storePath = (project.findProperty("BH_KEYSTORE") as String?) ?: ""
            if (storePath.isNotEmpty() && file(storePath).exists()) {
                storeFile = file(storePath)
                storePassword = (project.findProperty("BH_STORE_PASSWORD") as String?) ?: ""
                keyAlias = (project.findProperty("BH_KEY_ALIAS") as String?) ?: ""
                keyPassword = (project.findProperty("BH_KEY_PASSWORD") as String?) ?: ""
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            val releaseCfg = signingConfigs.getByName("release")
            if (releaseCfg.storeFile != null) {
                signingConfig = releaseCfg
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

    buildFeatures {
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.viewpager2:viewpager2:1.1.0")
}
