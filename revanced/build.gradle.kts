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

// Оглавление tgwl/: на Android (ReVanced Manager) патч не может прочитать оглавление своего .rvp
val tgwlIndex by tasks.registering {
    val out = layout.buildDirectory.file("generated/tgwl/index.txt")
    inputs.dir(kit); outputs.file(out)
    doLast {
        val root = file(kit)
        val names = fileTree(root) { include("lib/arm64-v8a/**", "jni/arm64-v8a/**") }.files
            .map { it.relativeTo(root).invariantSeparatorsPath }.sorted()
        out.get().asFile.apply { parentFile.mkdirs(); writeText(names.joinToString("\n", postfix = "\n")) }
    }
}

tasks.jar {
    archiveFileName.set("to-gis-with-love.rvp")
    // Название и версия, которые показывает ReVanced Manager (иначе «Unnamed»); версия — приложения для часов
    val ver = file("$kit/wear.properties").readLines().first { it.startsWith("versionName=") }.substringAfter("=")
    manifest.attributes(
        "Name" to "To GIS with love",
        "Version" to ver,
        "Description" to "Карта 2GIS на часах Wear OS",
        "Source" to "https://github.com/AlekseyKapustyanenko/To-GIS-with-love",
        "Website" to "https://github.com/AlekseyKapustyanenko/To-GIS-with-love",
        "License" to "MIT",
    )
    // extension — наш код одним dex; tgwl/ — нативные библиотеки, приложение для часов (Manager подпишет его своим
    // ключом), вставки в манифест
    from(kit) { include("extensions/tgwl.rve") }
    from(kit) { into("tgwl"); include("lib/arm64-v8a/**", "jni/arm64-v8a/**", "wear.properties", "wear.apk") }
    from(rootDir.resolve("../patcher/manifest-additions.xml")) { into("tgwl") }
    from(tgwlIndex) { into("tgwl") }
}
