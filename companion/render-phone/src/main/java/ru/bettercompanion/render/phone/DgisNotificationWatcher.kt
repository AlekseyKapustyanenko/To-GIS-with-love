package ru.bettercompanion.render.phone

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log

/**
 * Следит за уведомлением навигации основного 2GIS (каналы appBackgroundNavigationChannel*).
 * Движок Android Auto при старте завершает процесс основного 2GIS — во время ведения по маршруту
 * этого делать нельзя без явного согласия пользователя.
 */
class DgisNotificationWatcher : NotificationListenerService() {

    override fun onListenerConnected() {
        instance = this; Log.i(TAG, "connected, nav=${mainNavigationActive()}")
        try { activeNotifications.firstOrNull { NavRelay.isNav(it) }?.let { NavRelay.onPosted(this, it) } } catch (_: Throwable) {}
    }
    override fun onListenerDisconnected() { if (instance === this) instance = null }
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (NavRelay.isNav(sbn)) try { NavRelay.onPosted(this, sbn) } catch (t: Throwable) { Log.w(TAG, "relay: $t") }
    }
    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (NavRelay.isNav(sbn) && mainNavigationActive() != true) NavRelay.onRemoved(this)
    }

    companion object {
        private const val TAG = "BC/DgisWatcher"
        private const val PKG = "ru.dublgis.dgismobile"
        @Volatile private var instance: DgisNotificationWatcher? = null

        fun hasAccess(ctx: Context): Boolean {
            val flat = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: return false
            val me = ComponentName(ctx, DgisNotificationWatcher::class.java).flattenToString()
            return flat.split(':').any { it == me }
        }

        /** true — основной 2GIS ведёт по маршруту; null — не знаем (нет доступа к уведомлениям). */
        fun mainNavigationActive(): Boolean? {
            val l = instance ?: return null
            return try {
                l.activeNotifications.any {
                    it.packageName == PKG && (it.notification.channelId ?: "").startsWith("appBackgroundNavigation")
                }
            } catch (t: Throwable) {
                Log.w(TAG, "activeNotifications: $t"); null
            }
        }
    }
}
