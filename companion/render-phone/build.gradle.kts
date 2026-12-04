plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "ru.bettercompanion.render.phone"
    compileSdk = 35
    defaultConfig {
        applicationId = "ru.bettercompanion.render"
        minSdk = 29
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"
    }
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
    buildFeatures { aidl = true; buildConfig = true }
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
    testImplementation("junit:junit:4.13.2")
}
