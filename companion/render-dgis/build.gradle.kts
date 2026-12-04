plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Код render-phone для вшивания ВНУТРЬ 2GIS (patcher/patch.py). Сам APK не ставится: из него берётся dex →
// smali пакета ru.bettercompanion.* (Kotlin-рантайм R8 переносит в ru.bettercompanion.r8, чтобы не конфликтовать
// с котлином 2GIS). AIDL движка и Play Services — родные классы 2GIS (compileOnly / выкидываются при вшивании).
// Отличия от render-phone: нет UI и NotificationListener — своё уведомление навигации 2GIS видно через
// NotificationManager.getActiveNotifications(), а манёвры на часы шлёт сам 2GIS (протокол v3).
android {
    namespace = "ru.bettercompanion.render.phone"
    compileSdk = 35
    defaultConfig {
        applicationId = "ru.bettercompanion.dgisembed"
        minSdk = 31
        targetSdk = 34
        versionCode = 1
        versionName = "embed"
    }
    // Kotlin не умеет exclude в srcDirs — копируем исходники render-phone без UI/NotificationListener
    sourceSets["main"].java.srcDirs("src/main/java", layout.buildDirectory.dir("phone-src"))
    sourceSets["main"].aidl.srcDirs("../render-phone/src/main/aidl")
    buildFeatures { aidl = true; buildConfig = true }
    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            proguardFiles("embed-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(project(":render-common"))
    compileOnly("com.google.android.gms:play-services-wearable:18.2.0")
    // Установка приложения на часы по ADB через Wi‑Fi (Apache-2.0) + TLS 1.3 для сопряжения по коду (Apache-2.0)
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("org.conscrypt:conscrypt-android:2.5.3")
}

val phoneSrc by tasks.registering(Sync::class) {
    from("../render-phone/src/main/java")
    exclude("**/DebugActivity.kt", "**/DgisNotificationWatcher.kt", "**/NavRelay.kt")
    into(layout.buildDirectory.dir("phone-src"))
}
tasks.matching { it.name.startsWith("compile") || it.name.startsWith("pre") }.configureEach { dependsOn(phoneSrc) }
