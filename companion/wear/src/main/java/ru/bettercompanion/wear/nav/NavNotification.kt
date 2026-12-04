package ru.bettercompanion.wear.nav

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import ru.bettercompanion.wear.MainActivity
import ru.bettercompanion.wear.R

/**
 * Постоянное уведомление на время навигации: запасной путь открыть компаньон, если прошивка часов
 * запретит запуск Activity из фона, и иконка «текущего действия» на циферблате.
 */
object NavNotification {
    private const val CHANNEL = "nav"
    private const val ID = 7

    fun show(ctx: Context, m: Maneuver?) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (!nm.areNotificationsEnabled()) return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Навигация", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(Icon.createWithResource(ctx, R.drawable.ic_m_navigation))
            .setContentTitle(m?.headline?.takeIf { it.isNotBlank() } ?: "2GIS: маршрут")
            .setContentText(m?.details?.lineSequence()?.firstOrNull() ?: "Нажмите, чтобы открыть карту")
            .setCategory(Notification.CATEGORY_NAVIGATION)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setLocalOnly(true)
            .build()
        try { nm.notify(ID, n) } catch (_: SecurityException) {}
    }

    fun hide(ctx: Context) = ctx.getSystemService(NotificationManager::class.java)?.cancel(ID)
}
