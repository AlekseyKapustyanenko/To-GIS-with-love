plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Гибрид: тайловая карта (из модуля wear) + карта, нарисованная движком 2GIS на телефоне (из render-wear),
// режим выбирается по ситуации. Пара на телефоне — render-phone (тот же applicationId, тот же ключ):
// он же пересылает манёвры из уведомления стокового 2GIS. Ставится вместо render-wear.
android {
    namespace = "ru.bettercompanion.hybrid"
    compileSdk = 35
    defaultConfig {
        applicationId = "ru.bettercompanion.render"
        minSdk = 30
        targetSdk = 34
        versionCode = 2
        versionName = "0.2.0-hybrid"
    }
    sourceSets["main"].java.srcDirs(
        "src/main/java",
        "../wear/src/main/java/ru/bettercompanion/wear/map",   // MapView, TileCache, TilePrefetcher, MapKit
        "../render-wear/src/main/java",                        // FrameView, Link, PhoneMapController, PhoneListenerService
    )
    signingConfigs {
        create("bc") {
            storeFile = rootProject.file("../keys/release.jks")
            storePassword = System.getenv("TGWL_KEY_PASS") ?: System.getenv("BC_KEY_PASS") ?: "bettercompanion"
            keyAlias = "bc"
            keyPassword = System.getenv("TGWL_KEY_PASS") ?: System.getenv("BC_KEY_PASS") ?: "bettercompanion"
        }
    }
    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("bc") }
        getByName("release") { signingConfig = signingConfigs.getByName("bc"); isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(project(":render-common"))
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("com.google.android.gms:play-services-wearable:18.2.0")
    implementation("com.google.android.gms:play-services-location:21.3.0")
    testImplementation("junit:junit:4.13.2")
}
