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
    sourceSets["main"].java.srcDirs("src/main/java", layout.buildDirectory.dir("phone-src"), layout.buildDirectory.dir("changelog-src"))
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

// CHANGELOG.md → ru.bettercompanion.watchsetup.ChangelogData: «Что нового» на телефоне после обновления (WhatsNew).
// Ресурсы этого модуля в 2GIS не попадают (вшивается только код), поэтому текст — строковыми константами.
val changelogSrc by tasks.registering {
    val src = rootProject.file("../CHANGELOG.md")
    val out = layout.buildDirectory.dir("changelog-src")
    inputs.file(src)
    outputs.dir(out)
    doLast {
        val head = Regex("""^## (\d+(?:\.\d+)*)\s*(?:—|-)\s*(\S.*)$""")
        val entries = mutableListOf<Triple<String, String, MutableList<String>>>()
        for (line in src.readLines()) {
            val m = head.find(line.trim())
            when {
                m != null -> entries += Triple(m.groupValues[1], m.groupValues[2].trim(), mutableListOf())
                line.startsWith("## ") -> entries += Triple("", "", mutableListOf()) // не версия — пропускаем раздел
                entries.isNotEmpty() -> entries.last().third += line
            }
        }
        fun plain(s: String) = s.replace(Regex("""[`*]"""), "")
        fun body(lines: List<String>): String {
            val r = StringBuilder()
            for (l in lines) {
                val t = l.trim()
                when {
                    t.isEmpty() -> continue
                    t.startsWith("### ") -> r.append(if (r.isEmpty()) "" else "\n").append(plain(t.removePrefix("### ")) + ":")
                    t.startsWith("- ") -> r.append(if (r.isEmpty()) "" else "\n").append("• ").append(plain(t.removePrefix("- ")))
                    else -> r.append(if (r.isEmpty()) "" else if (l.startsWith(" ")) " " else "\n").append(plain(t))
                }
            }
            return r.toString()
        }
        fun lit(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
        val rows = entries.filter { it.first.isNotEmpty() }.joinToString(",\n") { (v, d, ls) ->
            "        {${lit(v)}, ${lit(d)}, ${lit(body(ls))}}"
        }
        val dir = out.get().asFile.resolve("ru/bettercompanion/watchsetup").apply { mkdirs() }
        dir.resolve("ChangelogData.java").writeText(
            "package ru.bettercompanion.watchsetup;\n\n// Сгенерировано из CHANGELOG.md (render-dgis/build.gradle.kts)\n" +
            "final class ChangelogData {\n    private ChangelogData() {}\n    /** {версия, дата, текст}; новые сверху. */\n" +
            "    static final String[][] ENTRIES = {\n$rows\n    };\n}\n", Charsets.UTF_8)
    }
}
tasks.matching { it.name.startsWith("compile") || it.name.startsWith("pre") }.configureEach { dependsOn(phoneSrc, changelogSrc) }
