package ru.bettercompanion.patches

import com.android.apksig.ApkSigner
import java.io.File
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate

/**
 * Ключ подписи ReVanced Manager. Патч выполняется внутри Manager (в его процессе или в отдельном с тем же uid),
 * поэтому может прочитать его хранилище и подписать им приложение для часов — тем же ключом, которым Manager
 * подпишет 2GIS. Тогда ПК не нужен вовсе.
 *
 * Manager (проверено на 2.6.0): хранилище BKS `<данные>/app_signing/manager.keystore`, имя и пароль ключа — в
 * DataStore `<данные>/files/datastore/settings.preferences_pb` (`keystore_alias`, `keystore_pass`), по умолчанию
 * оба «ReVanced».
 */
internal class ManagerKey private constructor(private val key: PrivateKey, private val chain: List<X509Certificate>) {

    fun sign(input: File, output: File) {
        val signer = ApkSigner.SignerConfig.Builder("BC", key, chain).build()
        ApkSigner.Builder(listOf(signer)).setInputApk(input).setOutputApk(output)
            .setV1SigningEnabled(true).setV2SigningEnabled(true).setV3SigningEnabled(true)
            .build().sign()
    }

    companion object {
        private const val DEFAULT = "ReVanced"

        /** [anyPatchFile] — любой файл в рабочем каталоге патча: Manager держит его внутри своих данных. */
        fun find(anyPatchFile: File): ManagerKey? {
            val data = generateSequence(anyPatchFile.absoluteFile) { it.parentFile }
                .firstOrNull { File(it, "app_signing/manager.keystore").isFile } ?: return null
            val prefs = File(data, "files/datastore/settings.preferences_pb").takeIf { it.isFile }
                ?.let { runCatching { stringPrefs(it.readBytes()) }.getOrNull() } ?: emptyMap()
            val alias = prefs["keystore_alias"] ?: DEFAULT
            val pass = (prefs["keystore_pass"] ?: DEFAULT).toCharArray()
            val ks = bks().apply { File(data, "app_signing/manager.keystore").inputStream().use { load(it, null) } }
            val key = ks.getKey(alias, pass) as? PrivateKey ?: return null
            val chain = ks.getCertificateChain(alias)?.map { it as X509Certificate } ?: return null
            return ManagerKey(key, chain)
        }

        private fun bks(): KeyStore = runCatching { KeyStore.getInstance("BKS") }.getOrElse {
            val bc = Class.forName("org.bouncycastle.jce.provider.BouncyCastleProvider")
                .getDeclaredConstructor().newInstance() as java.security.Provider
            KeyStore.getInstance("BKS", bc)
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
