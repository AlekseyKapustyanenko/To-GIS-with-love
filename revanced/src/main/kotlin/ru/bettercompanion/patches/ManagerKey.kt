package ru.bettercompanion.patches

import app.revanced.library.ApkUtils
import java.io.File
import java.util.logging.Logger

/**
 * Ключ подписи ReVanced Manager. Патч выполняется внутри Manager (в его процессе или в отдельном с тем же uid),
 * поэтому может подписать приложение для часов тем же ключом, которым Manager подпишет 2GIS. Тогда ПК не нужен.
 *
 * Manager (проверено на 2.6.0): хранилище `<данные>/app_signing/manager.keystore`, имя и пароль ключа — в
 * DataStore `<данные>/files/datastore/settings.preferences_pb` (`keystore_alias`, `keystore_pass`), по умолчанию
 * оба «ReVanced». Подписываем той же функцией revanced-library, что и Manager: при первом патче хранилища ещё нет
 * (Manager создаёт его при подписи), и она создаёт его так же, как создал бы Manager.
 */
internal class ManagerKey private constructor(private val details: ApkUtils.KeyStoreDetails) {

    fun sign(input: File, output: File) = ApkUtils.signApk(input, output, details.alias, details)

    companion object {
        private const val DEFAULT = "ReVanced"
        private val log = Logger.getLogger("To GIS with love")

        /** [anyPatchFile] — любой файл в рабочем каталоге патча: Manager держит его внутри своих данных. */
        fun find(anyPatchFile: File): ManagerKey? {
            // getDir("signing") Manager создаёт при запуске, сам файл хранилища — при первой подписи
            val data = generateSequence(anyPatchFile.absoluteFile) { it.parentFile }
                .firstOrNull { File(it, "app_signing").isDirectory && File(it, "files").isDirectory }
            if (data == null) {
                log.info("Ключ ReVanced Manager не найден (патч не в Manager?) — приложение для часов не вшивается")
                return null
            }
            val prefs = File(data, "files/datastore/settings.preferences_pb").takeIf { it.isFile }
                ?.let { runCatching { stringPrefs(it.readBytes()) }.getOrNull() } ?: emptyMap()
            val alias = prefs["keystore_alias"] ?: DEFAULT
            val pass = prefs["keystore_pass"] ?: DEFAULT
            val ks = File(data, "app_signing/manager.keystore")
            log.info("Приложение для часов подписывается ключом ReVanced Manager «$alias»" +
                if (ks.isFile) "" else " (хранилища ещё нет — создаётся, как это сделал бы Manager)")
            return ManagerKey(ApkUtils.KeyStoreDetails(ks, null, alias, pass))
        }

        /** Строковые значения из Preferences DataStore: PreferenceMap{1: map<string, Value{5: string}>}. */
        private fun stringPrefs(b: ByteArray): Map<String, String> {
            val out = HashMap<String, String>()
            val top = Proto(b, 0, b.size)
            while (top.more()) {
                val (field, entry) = top.next()
                if (field != 1 || entry !is Proto) continue
                var k: String? = null; var v: String? = null
                while (entry.more()) {
                    val (f, x) = entry.next()
                    if (f == 1 && x is Proto) k = x.string()
                    if (f == 2 && x is Proto) while (x.more()) { val (vf, vx) = x.next(); if (vf == 5 && vx is Proto) v = vx.string() }
                }
                if (k != null && v != null) out[k] = v
            }
            return out
        }

        private class Proto(val b: ByteArray, var p: Int, val end: Int) {
            fun more() = p < end
            fun string() = String(b, p, end - p, Charsets.UTF_8)
            private fun varint(): Long { var r = 0L; var s = 0; while (true) { val x = b[p++].toInt(); r = r or ((x and 0x7f).toLong() shl s); if (x >= 0) return r; s += 7 } }
            /** Поле: номер и Proto для length-delimited, иначе Unit. */
            fun next(): Pair<Int, Any> {
                val tag = varint(); val field = (tag ushr 3).toInt()
                return field to when ((tag and 7).toInt()) {
                    0 -> { varint(); Unit }
                    1 -> { p += 8; Unit }
                    5 -> { p += 4; Unit }
                    2 -> { val n = varint().toInt(); Proto(b, p, p + n).also { p += n } }
                    else -> throw IllegalStateException("protobuf: тип ${tag and 7}")
                }
            }
        }
    }
}
