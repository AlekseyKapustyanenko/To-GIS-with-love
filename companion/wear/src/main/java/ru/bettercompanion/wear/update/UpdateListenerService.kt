package ru.bettercompanion.wear.update

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import java.io.File

/**
 * Обновление по Bluetooth: пропатченный 2GIS присылает новую версию приложения каналом /tgwl/apk
 * (см. WatchSetup на телефоне). Принимаем файл и предлагаем установить (InstallActivity — подтверждение системы).
 */
class UpdateListenerService : WearableListenerService() {

    override fun onChannelOpened(channel: ChannelClient.Channel) {
        if (channel.path != PATH) return
        val f = File(cacheDir, "update.apk"); f.delete()
        val cc = Wearable.getChannelClient(this)
        Log.i(TAG, "receiving update from ${channel.nodeId}")
        cc.registerChannelCallback(channel, object : ChannelClient.ChannelCallback() {
            override fun onInputClosed(c: ChannelClient.Channel, reason: Int, err: Int) {
                cc.unregisterChannelCallback(c, this)
                if (reason == CLOSE_REASON_NORMAL && f.length() > 0) ready(applicationContext, f)
                else Log.w(TAG, "update transfer failed: reason=$reason err=$err")
            }
        })
        cc.receiveFile(channel, Uri.fromFile(f), false)
    }

    companion object {
        const val PATH = "/tgwl/apk"
        private const val TAG = "TGWL_Update"
        private const val CH = "tgwl_update"

        fun ready(ctx: Context, f: File) {
            Log.i(TAG, "update received: ${f.length()} bytes")
            val i = Intent(ctx, InstallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH, "Обновления", NotificationManager.IMPORTANCE_HIGH))
            val n = Notification.Builder(ctx, CH)
                .setSmallIcon(ru.bettercompanion.wear.R.drawable.ic_m_navigation)
                .setContentTitle("Обновление To GIS with love")
                .setContentText("Нажмите, чтобы установить")
                .setContentIntent(PendingIntent.getActivity(ctx, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                .setAutoCancel(true).build()
            try { nm.notify(0x7467, n) } catch (_: SecurityException) {}
            // Если система разрешит — сразу открываем экран установки (иначе остаётся уведомление)
            try { ctx.startActivity(i) } catch (_: Exception) {}
        }
    }
}
