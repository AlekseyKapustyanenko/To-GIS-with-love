package ru.bettercompanion.watchsetup

import android.content.Context
import android.os.Build
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.concurrent.TimeUnit

/**
 * ADB-клиент к часам (Wear OS «Отладка по Wi‑Fi»): сопряжение по коду, подключение, установка APK.
 * Протокол — библиотека libadb-android (Apache-2.0); здесь только ключ телефона и самоподписанный сертификат,
 * которые она требует. Ключ хранится в files/tgwl-adb — после первого сопряжения часы его помнят.
 */
class WatchAdb private constructor(private val key: PrivateKey, private val cert: Certificate) : AbsAdbConnectionManager() {

    init {
        setApi(Build.VERSION.SDK_INT)
        setTimeout(15, TimeUnit.SECONDS)
        // Часы при первом подключении без сопряжения (adb tcpip, эмулятор) спрашивают «Разрешить отладку?» — ждём ответа
        setThrowOnUnauthorised(false)
    }

    override fun getPrivateKey() = key
    override fun getCertificate() = cert
    override fun getDeviceName() = "To GIS with love"

    /** Поставить APK (`cmd package install -S`): поток байтов прямо в установщик часов. Возвращает ответ pm. */
    fun install(apk: File, replaceIncompatible: Boolean, log: (String) -> Unit): String {
        var out = installOnce(apk)
        if (out.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE") && replaceIncompatible) {
            // На часах стоит приложение с тем же именем пакета, подписанное другим ключом (оригинальный компаньон 2GIS
            // или наша старая сборка) — поверх не встать, только удалить и поставить заново.
            log("На часах другая подпись — удаляю старое приложение…")
            log(exec("pm uninstall $PKG").trim())
            out = installOnce(apk)
        }
        if (out.contains("Success")) {
            // Дальнейшие обновления придут по Bluetooth и ставятся самим приложением. На Wear OS нет экрана
            // «Установка неизвестных приложений», поэтому разрешение выдаём сейчас, пока есть ADB. Заодно — геопозиция
            // и уведомления, чтобы при первом запуске на часах не было вопросов.
            exec("appops set $PKG REQUEST_INSTALL_PACKAGES allow")
            for (p in listOf("ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "POST_NOTIFICATIONS"))
                exec("pm grant $PKG android.permission.$p")
        }
        return out.trim()
    }

    private fun installOnce(apk: File): String {
        val s = openStream("exec:cmd package install -r -S ${apk.length()}")
        s.openOutputStream().use { os -> apk.inputStream().use { it.copyTo(os, 64 * 1024) }; os.flush() }
        return s.openInputStream().use { readAll(it) }
    }

    fun exec(cmd: String): String = openStream("exec:$cmd").openInputStream().use { readAll(it) }

    private fun readAll(i: InputStream): String {
        val b = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (true) { val n = try { i.read(buf) } catch (_: Exception) { -1 }; if (n < 0) break; b.write(buf, 0, n) }
        return b.toString("UTF-8")
    }

    companion object {
        const val PKG = "ru.dublgis.dgismobile"
        @Volatile private var instance: WatchAdb? = null

        fun get(ctx: Context): WatchAdb = instance ?: synchronized(this) {
            instance ?: create(ctx).also { instance = it }
        }

        private fun create(ctx: Context): WatchAdb {
            val dir = File(ctx.filesDir, "tgwl-adb").apply { mkdirs() }
            val kf = File(dir, "key.pk8"); val cf = File(dir, "cert.der")
            if (!kf.exists() || !cf.exists()) {
                val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.genKeyPair()
                cf.writeBytes(SelfSignedCert.build(kp.public.encoded, kp.private, "tgwl"))
                kf.writeBytes(kp.private.encoded)
            }
            val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(kf.readBytes()))
            val cert = CertificateFactory.getInstance("X.509").generateCertificate(cf.inputStream())
            return WatchAdb(key, cert)
        }
    }
}

/** Минимальный самоподписанный X.509 v3 (SHA256withRSA) — без BouncyCastle. */
internal object SelfSignedCert {
    private fun len(n: Int): ByteArray = when {
        n < 0x80 -> byteArrayOf(n.toByte())
        n < 0x100 -> byteArrayOf(0x81.toByte(), n.toByte())
        n < 0x10000 -> byteArrayOf(0x82.toByte(), (n shr 8).toByte(), n.toByte())
        else -> byteArrayOf(0x83.toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())
    }
    private fun tlv(tag: Int, vararg parts: ByteArray): ByteArray {
        val body = parts.fold(ByteArray(0)) { a, b -> a + b }
        return byteArrayOf(tag.toByte()) + len(body.size) + body
    }
    private fun seq(vararg p: ByteArray) = tlv(0x30, *p)
    private fun oid(vararg arcs: Int): ByteArray {
        val out = ByteArrayOutputStream(); out.write(arcs[0] * 40 + arcs[1])
        for (a in arcs.drop(2)) {
            val tmp = ArrayList<Int>(); var v = a
            do { tmp.add(v and 0x7f); v = v shr 7 } while (v > 0)
            for (i in tmp.indices.reversed()) out.write(tmp[i] or (if (i > 0) 0x80 else 0))
        }
        return tlv(0x06, out.toByteArray())
    }
    private fun name(cn: String) = seq(tlv(0x31, seq(oid(2, 5, 4, 3), tlv(0x0c, cn.toByteArray()))))

    fun build(spki: ByteArray, key: PrivateKey, cn: String): ByteArray {
        val alg = seq(oid(1, 2, 840, 113549, 1, 1, 11), byteArrayOf(0x05, 0x00))
        val tbs = seq(
            tlv(0xa0, tlv(0x02, byteArrayOf(2))),                       // version v3
            tlv(0x02, BigInteger.valueOf(System.currentTimeMillis()).toByteArray()),
            alg, name(cn),
            seq(tlv(0x17, "200101000000Z".toByteArray()), tlv(0x17, "491231235959Z".toByteArray())),
            name(cn), spki,
        )
        val sig = Signature.getInstance("SHA256withRSA").apply { initSign(key); update(tbs) }.sign()
        return seq(tbs, alg, tlv(0x03, byteArrayOf(0) + sig))
    }
}
