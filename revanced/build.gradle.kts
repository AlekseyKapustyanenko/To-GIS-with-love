plugins { kotlin("jvm") version "2.3.10" }

// Компилируем против revanced-cli-*-all.jar: в нём уже есть revanced-patcher и smali/dexlib2. Так не нужен
// доступ к GitHub Packages, где ReVanced публикует библиотеки (там обязателен токен).
val cliJar = providers.gradleProperty("revancedCli").orNull ?: error("нужно -PrevancedCli=<revanced-cli-all.jar> (см. patch.py rvp)")
val kit = providers.gradleProperty("kit").orNull ?: error("нужно -Pkit=<каталог набора> (см. patch.py rvp)")

dependencies { compileOnly(files(cliJar)) }

// Байткод Java 17 (revanced-cli работает от Java 17), компилятор — любой установленный JDK 17+
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        // revanced-patcher в revanced-cli собран Kotlin 2.3 с флагом pre-release; формат метаданных тот же (2.3.0)
        freeCompilerArgs.add("-Xskip-prerelease-check")
    }
}

tasks.jar {
    archiveFileName.set("to-gis-with-love.rvp")
    // extension — наш код одним dex; tgwl/ — нативные библиотеки, данные приложения для часов, вставки в манифест
    from(kit) { include("extensions/tgwl.rve") }
    from(kit) { into("tgwl"); include("lib/arm64-v8a/**", "jni/arm64-v8a/**", "wear.properties") }
    from(rootDir.resolve("../patcher/manifest-additions.xml")) { into("tgwl") }
}
