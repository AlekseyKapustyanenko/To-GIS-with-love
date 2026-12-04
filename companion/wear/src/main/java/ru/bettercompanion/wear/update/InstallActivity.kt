package ru.bettercompanion.wear.update

import android.app.Activity
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageInstaller
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.widget.TextView
import java.io.File

/** Установка присланного обновления через PackageInstaller (система спросит подтверждение). */
class InstallActivity : Activity() {
    private lateinit var msg: TextView
    private var askedPermission = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        msg = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 15f; gravity = Gravity.CENTER; setPadding(40, 40, 40, 40)
            text = "Устанавливаю обновление…"
        }
        setContentView(msg)
        getSystemService(NotificationManager::class.java).cancel(0x7467)
        if (b == null) handle(intent)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); handle(i) }

    override fun onResume() {
        super.onResume()
        // Вернулись из настроек «Установка неизвестных приложений»
        if (askedPermission && packageManager.canRequestPackageInstalls()) { askedPermission = false; install() }
    }

    private fun handle(i: Intent) {
        if (i.action == ACTION_STATUS) return status(i)
        if (!packageManager.canRequestPackageInstalls()) {
            msg.text = "Разрешите приложению устанавливать обновления и вернитесь сюда"
            askedPermission = true
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            } catch (e: Exception) {
                msg.text = "Включите «Установка неизвестных приложений» для To GIS with love в настройках часов"
            }
            return
        }
        install()
    }

    private fun install() {
        val f = File(cacheDir, "update.apk")
        if (!f.exists()) { msg.text = "Файл обновления не найден"; return }
        try {
            val pi = packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(packageName) }
            val id = pi.createSession(params)
            pi.openSession(id).use { s ->
                s.openWrite("base.apk", 0, f.length()).use { os -> f.inputStream().use { it.copyTo(os) }; s.fsync(os) }
                val back = Intent(this, InstallActivity::class.java).setAction(ACTION_STATUS)
                s.commit(PendingIntent.getActivity(this, id, back, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT).intentSender)
            }
        } catch (e: Exception) {
            Log.w(TAG, "install", e); msg.text = "Ошибка установки: ${e.message}"
        }
    }

    private fun status(i: Intent) {
        when (val st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                // Статус может прийти дважды — второй диалог подтверждения не нужен
                val sid = i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
                if (sid == confirmedSession) return
                confirmedSession = sid
                @Suppress("DEPRECATION") val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirm != null) startActivity(confirm)
            }
            PackageInstaller.STATUS_SUCCESS -> { msg.text = "Обновлено"; File(cacheDir, "update.apk").delete() }
            else -> {
                Log.w(TAG, "install status $st: ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                msg.text = "Не установлено: ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: st}"
            }
        }
    }

    companion object {
        private var confirmedSession = -1
        private const val TAG = "TGWL_Update"
        private const val ACTION_STATUS = "ru.bettercompanion.wear.INSTALL_STATUS"
    }
}
