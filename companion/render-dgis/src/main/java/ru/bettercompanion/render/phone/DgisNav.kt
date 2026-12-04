package ru.bettercompanion.render.phone

import android.app.NotificationManager
import android.content.Context
import android.service.notification.StatusBarNotification

/**
 * Внутри 2GIS: навигация основного приложения видна по его же уведомлению (канал appBackgroundNavigation*),
 * NotificationManager отдаёт уведомления своего пакета без всяких разрешений.
 */
object DgisNotificationWatcher {
    /** true — 2GIS ведёт по маршруту (движок запускать нельзя: он закроет основной процесс). */
    fun mainNavigationActive(): Boolean? {
        val c: Context = RenderService.instance ?: return null
        return try {
            c.getSystemService(NotificationManager::class.java).activeNotifications.any { NavRelay.isNav(it) }
        } catch (_: Throwable) { null }
    }
}

/** Манёвры на часы шлёт сам 2GIS (протокол v3), здесь пересылать нечего. */
object NavRelay {
    fun isNav(sbn: StatusBarNotification): Boolean {
        val n = sbn.notification
        if (!(n.channelId ?: "").startsWith("appBackgroundNavigation")) return false
        val ex = n.extras
        val text = "${ex.getCharSequence("android.title") ?: ""} ${ex.getCharSequence("android.text") ?: ""}"
        return !text.contains("Android Auto") // уведомление самого движка
    }
    @Suppress("UNUSED_PARAMETER") fun resend(ctx: Context, node: String) {}
}
