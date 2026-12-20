package ru.bettercompanion.watchsetup

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.Wearable
import java.io.File
import java.util.Properties

/**
 * Приложение для часов, вшитое в пропатченный 2GIS (assets/tgwl/wear.apk, подписано тем же ключом — patch.py).
 *
 *  - При старте 2GIS смотрим подключённые часы: на часах приложения нет → уведомление «Установить на часы»
 *    (по ADB через Wi‑Fi, см. WatchSetupActivity); есть, но старее вшитого → «Обновить» (по Bluetooth через
 *    Wear Data Layer: APK уходит каналом /tgwl/apk, часы ставят его сами после подтверждения).
 *  - Версию приложения на часах узнаём по capability `tgwl_ver_<versionCode>`, которую оно объявляет.
 */
object WatchSetup {
    private const val TAG = "TGWL_Setup"
    const val CHANNEL_PATH = "/tgwl/apk"
    private const val NOTIF_CHANNEL = "tgwl_watch"
    private const val NOTIF_ID = 0x7467

    data class Watch(val id: String, val name: String, val version: Int?) // version == null — приложения нет

    class Bundled(val versionCode: Int, val versionName: String)

    fun bundled(ctx: Context): Bundled? = try {
        val p = Properties().apply { ctx.assets.open("tgwl/wear.properties").use { load(it) } }
        Bundled(p.getProperty("versionCode").toInt(), p.getProperty("versionName", ""))
    } catch (_: Exception) { null }

    /** Копия вшитого APK в кэше (нужен файл: для ADB — размер заранее, для канала — Uri). */
    fun apkFile(ctx: Context): File {
        val f = File(ctx.cacheDir, "tgwl-wear.apk")
        val b = bundled(ctx)
        val stamp = File(ctx.cacheDir, "tgwl-wear.ver")
        if (!f.exists() || stamp.takeIf { it.exists() }?.readText() != b?.versionCode.toString()) {
            ctx.assets.open("tgwl/wear.apk").use { i -> f.outputStream().use { i.copyTo(it) } }
            stamp.writeText(b?.versionCode.toString())
        }
        return f
    }

    /** Подключённые часы и версия нашего приложения на них. Блокирующий вызов — не из главного потока. */
    fun watches(ctx: Context): List<Watch> {
        val nodes = Tasks.await(Wearable.getNodeClient(ctx).connectedNodes)
        val caps = Tasks.await(Wearable.getCapabilityClient(ctx).getAllCapabilities(CapabilityClient.FILTER_REACHABLE))
        val ver = HashMap<String, Int>()
        for ((name, info) in caps) {
            val v = name.removePrefix("tgwl_ver_").takeIf { name.startsWith("tgwl_ver_") }?.toIntOrNull() ?: continue
            for (n in info.nodes) ver[n.id] = maxOf(ver[n.id] ?: 0, v)
        }
        return nodes.map { Watch(it.id, it.displayName, ver[it.id]) }
    }

    /** Из BcRoute.init (основной процесс 2GIS): через 20 с после старта — проверка и при необходимости уведомление. */
    @JvmStatic
    fun schedule(ctx: Context) = schedule(ctx.applicationContext, 20_000, 0)

    private fun schedule(app: Context, delay: Long, attempt: Int) {
        Handler(Looper.getMainLooper()).postDelayed({ Thread({ check(app, attempt) }, "tgwl-setup").start() }, delay)
    }

    private fun check(ctx: Context, attempt: Int) {
        // «Что нового» — и без приложения для часов в APK (патч через CLI без опции)
        val news = try { WhatsNew.pending(ctx) } catch (e: Throwable) { Log.w(TAG, "changelog: $e"); emptyList() }
        val b = bundled(ctx)
        val ws = if (b == null) emptyList() else try { watches(ctx) } catch (e: Exception) { Log.w(TAG, "nodes: $e"); if (news.isEmpty()) return; emptyList() }
        if (ws.any { it.version != null }) markInstalled(ctx)
        val missing = ws.firstOrNull { it.version == null }
        val old = ws.firstOrNull { b != null && it.version != null && it.version < b.versionCode }
        if (b != null) setLauncher(ctx, missing != null || old != null || ws.isEmpty() && !installedSomewhere(ctx))
        val prefs = ctx.getSharedPreferences("tgwl", Context.MODE_PRIVATE)
        // Не напоминать чаще раза в сутки об одном и том же
        val w = (missing ?: old)?.takeIf { w ->
            prefs.getString("notified", null) != "${w.id}:${w.version}:${b?.versionCode}" ||
                System.currentTimeMillis() - prefs.getLong("notifiedAt", 0) >= 86_400_000
        }
        if (w == null && news.isEmpty()) return
        // При первом запуске 2GIS через 20 с пользователь ещё в онбординге и не разрешил уведомления: напоминание
        // молча пропало бы и засчиталось. Ждём разрешения (проверка раз в минуту, до получаса)
        if (!ctx.getSystemService(NotificationManager::class.java).areNotificationsEnabled()) {
            if (attempt < 30) schedule(ctx, 60_000, attempt + 1)
            return
        }
        if (w != null) prefs.edit().putString("notified", "${w.id}:${w.version}:${b?.versionCode}").putLong("notifiedAt", System.currentTimeMillis()).apply()
        if (news.isNotEmpty()) WhatsNew.markSeen(ctx)
        val ver = WhatsNew.current?.version ?: b?.versionName ?: ""
        val action = when {
            w == null -> null
            w.version == null -> "Нажмите, чтобы установить To GIS with love на часы «${w.name}»"
            else -> "Нажмите, чтобы обновить приложение на часах «${w.name}»"
        }
        val (title, text) = when {
            news.isNotEmpty() -> "To GIS with love обновлён до $ver" to (action ?: "Что нового — нажмите, чтобы посмотреть")
            w!!.version == null -> "Карта 2GIS на часах «${w.name}»" to "Нажмите, чтобы установить To GIS with love на часы"
            else -> "Обновление для часов «${w.name}»" to "To GIS with love ${b?.versionName}: нажмите, чтобы обновить"
        }
        val big = if (news.isEmpty()) null else listOfNotNull(action, WhatsNew.format(news)).joinToString("\n\n")
        notify(ctx, title, text, big)
    }

    /** Ярлык в лаунчере телефона — пока есть что ставить на часы (уведомление можно смахнуть). */
    private fun setLauncher(ctx: Context, on: Boolean) {
        val cn = android.content.ComponentName(ctx, "ru.bettercompanion.watchsetup.Launcher")
        val st = if (on) android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        try {
            if (ctx.packageManager.getComponentEnabledSetting(cn) != st)
                ctx.packageManager.setComponentEnabledSetting(cn, st, android.content.pm.PackageManager.DONT_KILL_APP)
        } catch (e: Exception) { Log.w(TAG, "launcher: $e") }
    }

    /** Запоминаем, что на какие-то часы приложение уже ставили: без подключённых часов ярлык тогда не нужен. */
    private fun installedSomewhere(ctx: Context) = ctx.getSharedPreferences("tgwl", Context.MODE_PRIVATE).getBoolean("installed", false)
    fun markInstalled(ctx: Context) = ctx.getSharedPreferences("tgwl", Context.MODE_PRIVATE).edit().putBoolean("installed", true).apply()

    private fun notify(ctx: Context, title: String, text: String, big: String? = null) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(NOTIF_CHANNEL, "To GIS with love", NotificationManager.IMPORTANCE_DEFAULT))
        val pi = PendingIntent.getActivity(ctx, 0, Intent(ctx, WatchSetupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(ctx, NOTIF_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title).setContentText(text)
            .setContentIntent(pi).setAutoCancel(true)
            .apply { if (big != null) style = Notification.BigTextStyle().bigText(big) }
            .build()
        try { nm.notify(NOTIF_ID, n) } catch (e: SecurityException) { Log.w(TAG, "notify: $e") }
    }

    fun cancelNotification(ctx: Context) = ctx.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)

    /** Обновление по Bluetooth: APK каналом на часы. Блокирующий; true — часы приняли файл. */
    fun sendOverDataLayer(ctx: Context, nodeId: String): Boolean {
        val cc = Wearable.getChannelClient(ctx)
        val ch = Tasks.await(cc.openChannel(nodeId, CHANNEL_PATH))
        val done = java.util.concurrent.CountDownLatch(1)
        var ok = false
        val cb = object : ChannelClient.ChannelCallback() {
            override fun onOutputClosed(c: ChannelClient.Channel, reason: Int, err: Int) {
                if (c.path == ch.path && c.nodeId == ch.nodeId) { ok = reason == CLOSE_REASON_NORMAL; done.countDown() }
            }
            override fun onChannelClosed(c: ChannelClient.Channel, reason: Int, err: Int) {
                if (c.path == ch.path && c.nodeId == ch.nodeId) done.countDown()
            }
        }
        Tasks.await(cc.registerChannelCallback(ch, cb))
        try {
            Tasks.await(cc.sendFile(ch, Uri.fromFile(apkFile(ctx))))
            done.await(5, java.util.concurrent.TimeUnit.MINUTES)
        } finally {
            cc.unregisterChannelCallback(ch, cb)
        }
        return ok
    }
}
