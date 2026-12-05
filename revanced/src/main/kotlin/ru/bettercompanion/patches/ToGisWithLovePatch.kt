package ru.bettercompanion.patches

import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.firstClassDef
import app.revanced.patcher.patch.PatchException
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patcher.patch.resourcePatch
import app.revanced.patcher.patch.stringOption
import org.w3c.dom.Element
import java.io.File
import java.io.InputStream
import javax.xml.parsers.DocumentBuilderFactory

private const val PACKAGE = "ru.dublgis.dgismobile"
private const val APPLICATION = "Lru/dublgis/dgismobile/GrymMobileApplication;"

private object Res
private fun res(path: String): InputStream =
    Res::class.java.getResourceAsStream("/tgwl/$path") ?: throw PatchException("в .rvp нет tgwl/$path")
private fun resNames(): List<String> =
    // Список файлов в tgwl/ (ресурсы лежат в нашем же .rvp — читаем его оглавление)
    java.util.jar.JarFile(File(Res::class.java.protectionDomain.codeSource.location.toURI())).use { jar ->
        jar.entries().toList().map { it.name }.filter { it.startsWith("tgwl/") && !it.endsWith("/") }.map { it.removePrefix("tgwl/") }
    }

/** Опция объявлена отдельно: CLI и Manager задают опции только именованному патчу, а читает её зависимость. */
private val wearApkOption = stringOption(
    name = "Приложение для часов",
    description = "Путь к APK приложения для часов, подписанному тем же ключом, что и пропатченный 2GIS " +
        "(patcher/patch.py делает это сам). Если не задан — 2GIS не будет предлагать установить его на часы.",
)

/**
 * Файлы и манифест: libbcroute.so и библиотеки ADB-клиента, приложение для часов (если передано),
 * сервисы процесса :bcrender, capability, по которой часы находят телефон с картой.
 */
private val filesAndManifestPatch = resourcePatch {
    apply {
        // Только arm64-v8a: libbcroute.so есть лишь под неё, а в 32-битном процессе перехватывать нечего.
        // (Проверить, какие ABI есть в APK, через get(dir, copy = true) нельзя — он скопировал бы и libv4android.so.)
        for (name in resNames()) {
            val dst = when {
                name.startsWith("lib/arm64-v8a/") -> name
                name.startsWith("jni/arm64-v8a/") -> "lib/" + name.removePrefix("jni/")
                else -> continue
            }
            get(dst, false).apply { parentFile.mkdirs(); res(name).use { i -> outputStream().use { i.copyTo(it) } } }
        }

        wearApkOption.value?.takeIf { it.isNotBlank() }?.let { path ->
            val apk = File(path).takeIf { it.isFile } ?: throw PatchException("нет файла $path")
            get("assets/tgwl", false).mkdirs()
            apk.copyTo(get("assets/tgwl/wear.apk", false), overwrite = true)
            res("wear.properties").use { i -> get("assets/tgwl/wear.properties", false).outputStream().use { i.copyTo(it) } }
        }

        document("AndroidManifest.xml").use { doc ->
            val manifest = doc.documentElement
            val perm = "android.permission.FOREGROUND_SERVICE_SPECIAL_USE"
            val perms = manifest.getElementsByTagName("uses-permission")
            if ((0 until perms.length).none { (perms.item(it) as Element).getAttribute("android:name") == perm }) {
                manifest.insertBefore(doc.createElement("uses-permission").apply { setAttribute("android:name", perm) },
                    manifest.getElementsByTagName("application").item(0))
            }
            val app = manifest.getElementsByTagName("application").item(0)
            val add = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(res("manifest-additions.xml")).documentElement
            val kids = add.childNodes
            for (i in 0 until kids.length) if (kids.item(i) is Element) app.appendChild(doc.importNode(kids.item(i), true))
        }

        document("res/values/arrays.xml").use { doc ->
            val items = doc.getElementsByTagName("item")
            val anchor = (0 until items.length).map { items.item(it) }.singleOrNull { it.textContent == "verify_remote_2gis_phone_app" }
                ?: throw PatchException("arrays.xml: не найдена capability verify_remote_2gis_phone_app")
            anchor.parentNode.appendChild(doc.createElement("item").apply { textContent = "bc_render_phone" })
        }
    }
}

@Suppress("unused")
val toGisWithLovePatch = bytecodePatch(
    name = "To GIS with love",
    description = "Карта 2GIS на часах Wear OS: линия маршрута (в том числе пешеходного), офлайн-карта движка 2GIS, " +
        "установка и обновление приложения на часах. Проверено на 2GIS 7.32.0.641; места перехвата в других версиях " +
        "находятся при запуске.",
) {
    compatibleWith(PACKAGE)
    wearApkOption()
    dependsOn(filesAndManifestPatch)
    extendWith("extensions/tgwl.rve")

    apply {
        // Application.onCreate → Tgwl.onCreate(this): грузит libbcroute.so и запускает мост маршрута; ошибки глотает сам
        val onCreate = firstClassDef(APPLICATION).methods.firstOrNull { it.name == "onCreate" && it.parameterTypes.isEmpty() }
            ?: throw PatchException("не найден $APPLICATION.onCreate()")
        onCreate.addInstructions(0, "invoke-static {p0}, Lru/bettercompanion/dgis/Tgwl;->onCreate(Landroid/content/Context;)V")
    }
}
