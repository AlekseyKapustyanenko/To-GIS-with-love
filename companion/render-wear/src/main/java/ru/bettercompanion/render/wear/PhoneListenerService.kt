package ru.bettercompanion.render.wear

import android.graphics.BitmapFactory
import android.util.Log
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import ru.bettercompanion.render.common.RenderProtocol as P

class PhoneListenerService : WearableListenerService() {
    override fun onMessageReceived(e: MessageEvent) {
        try {
            when {
                e.path.startsWith(P.FRAME_PREFIX) && Link.listener == null -> {
                    // Карту никто не смотрит (приложение закрыто/убито, а GMS поднял только этот сервис):
                    // не подтверждаем кадр, а просим телефон остановить движок.
                    Link.send(this, P.STOP, ByteArray(0), e.sourceNodeId)
                }
                e.path.startsWith(P.FRAME_PREFIX) -> {
                    // "/r/frame/<seq>/<gestureId>/<пределы зума: 1 — макс., 2 — мин.>[/lat,lon,zoom,tilt,bearing]"
                    val parts = e.path.removePrefix(P.FRAME_PREFIX).split('/')
                    val seq = parts[0]
                    val n = seq.toIntOrNull() ?: 0
                    // Два кадра в полёте могут прийти не по порядку: старый кадр не показываем
                    // (сервис на телефоне перезапустился — seq начался заново).
                    // Если кадров давно нет — сервис на телефоне перезапустился (после «уступить» 2GIS), seq начался заново
                    val stale = n <= Link.lastSeq && Link.lastSeq - n < 100 &&
                        android.os.SystemClock.elapsedRealtime() - Link.lastFrameAt < 2000
                    if (!stale) {
                        Link.lastSeq = n
                        parts.getOrNull(1)?.toIntOrNull()?.let { Link.lastAppliedGesture = it }
                        Link.zoomLimits = parts.getOrNull(2)?.toIntOrNull() ?: 0
                    }
                    // Подтверждаем сразу после декодирования — телефон шлёт следующий кадр.
                    val bmp = if (stale) null else BitmapFactory.decodeByteArray(e.data, 0, e.data.size)
                    Link.send(this, P.ACK, seq.toByteArray(), e.sourceNodeId)
                    if (bmp != null) Link.onFrame(bmp, e.data.size, Link.lastAppliedGesture, FrameCam.parse(parts.getOrNull(3)))
                }
                e.path == P.STATUS -> Link.onStatus(String(e.data))
                e.path == P.TRIP -> Link.onTrip(String(e.data))
                e.path == P.NAV -> Link.onNav(String(e.data))
                e.path == P.NAV_ICON -> BitmapFactory.decodeByteArray(e.data, 0, e.data.size)?.let { Link.onNavIcon(it) }
            }
        } catch (t: Throwable) {
            Log.e("BC/RWListener", e.path, t)
        }
    }
}
