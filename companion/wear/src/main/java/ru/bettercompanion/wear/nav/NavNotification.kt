package ru.bettercompanion.wear.nav

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import ru.bettercompanion.wear.MainActivity
import ru.bettercompanion.wear.R

/**
 * Постоянное уведомление на время навигации. Оно же — Ongoing Activity: значок приложения внизу циферблата
 * (как у таймера и музыки), тап по нему открывает карту. И запасной путь открыть компаньон, если прошивка часов
 * запретит запуск Activity из фона.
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
        val title = m?.headline?.takeIf { it.isNotBlank() } ?: "2GIS: маршрут"
        val nb = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_m_navigation)
            .setContentTitle(title)
            .setContentText(m?.details?.lineSequence()?.firstOrNull() ?: "Нажмите, чтобы открыть карту")
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setLocalOnly(true)
        try {
            OngoingActivity.Builder(ctx, ID, nb)
                .setStaticIcon(R.drawable.ic_m_navigation)
                .setTouchIntent(open)
                .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
                .setStatus(Status.Builder().addTemplate(title).build())
                .build()
                .apply(ctx)
        } catch (t: Throwable) {
            android.util.Log.w("BC/NavNotification", "ongoing activity: $t")
        }
        try { nm.notify(ID, nb.build()) } catch (_: SecurityException) {}
    }

    fun hide(ctx: Context) = ctx.getSystemService(NotificationManager::class.java)?.cancel(ID)
}
