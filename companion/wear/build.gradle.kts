plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Ключ должен совпадать с ключом, которым переподписан 2GIS (patcher/patch.py),
// иначе Wear Data Layer не доставит сообщения между телефоном и часами.
val keystoreFile = rootProject.file("../keys/release.jks")
val keyPass = System.getenv("TGWL_KEY_PASS") ?: System.getenv("BC_KEY_PASS") ?: "bettercompanion"

android {
    namespace = "ru.bettercompanion.wear"
    compileSdk = 35

    defaultConfig {
        // Тот же package, что у 2GIS и оригинального компаньона — требование Data Layer.
        applicationId = "ru.dublgis.dgismobile"
        minSdk = 30
        targetSdk = 34
        versionCode = 1008
        versionName = "0.3.4"
        resValue("string", "tgwl_ver", "tgwl_ver_$versionCode")
    }

    signingConfigs {
        create("bc") {
            storeFile = keystoreFile
            storePassword = keyPass
            keyAlias = "bc"
            keyPassword = keyPass
            enableV1Signing = false
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("bc")
        }
        release {
            signingConfig = signingConfigs.getByName("bc")
            isMinifyEnabled = false
        }
    }

    // Единое приложение на часах: тайлы + карта, нарисованная движком 2GIS на телефоне (код render-wear),
    // режим выбирается автоматически (ModePolicy). Пара на телефоне — пропатченный 2GIS (patcher/patch.py).
    sourceSets["main"].java.srcDirs("src/main/java", "../render-wear/src/main/java")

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
    // Ongoing Activity: значок приложения на циферблате во время навигации (как у таймера/музыки)
    implementation("androidx.wear:wear-ongoing:1.0.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    // play-services тянут старый fragment; registerForActivityResult требует ≥ 1.3 (lint release)
    implementation("androidx.fragment:fragment-ktx:1.8.5")
    implementation("com.google.android.gms:play-services-wearable:18.2.0")
    implementation("com.google.android.gms:play-services-location:21.3.0")
    implementation(project(":render-common"))
    testImplementation("junit:junit:4.13.2")
}
