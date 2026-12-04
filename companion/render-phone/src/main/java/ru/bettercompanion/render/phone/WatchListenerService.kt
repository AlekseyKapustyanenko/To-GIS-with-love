package ru.bettercompanion.render.phone

import android.util.Log
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import ru.bettercompanion.render.common.RenderProtocol as P

/** Команды от часов. START поднимает foreground-сервис (разрешено: приходит из GMS с allowlist-окном). */
class WatchListenerService : WearableListenerService() {
    override fun onMessageReceived(e: MessageEvent) {
        val a = P.parse(e.data)
        if (e.path != P.ACK) Log.v(TAG, "← ${e.path} ${String(e.data)}")
        try {
            if (e.path != P.NAV_REQUEST) RenderService.instance?.heard()
            when (e.path) {
                P.START -> RenderService.start(this,
                    a[0].toInt(), a[1].toInt(), a[2].toInt(), a.getOrNull(3) == "1", a.getOrNull(4)?.toIntOrNull() ?: 8,
                    e.sourceNodeId, force = a.getOrNull(5) == "1")
                P.STOP -> RenderService.stop(this)
                P.SCROLL -> RenderService.instance?.scroll(a[0].toFloat(), a[1].toFloat(), a.getOrNull(2)?.toIntOrNull() ?: 0)
                P.SCALE -> RenderService.instance?.scale(a[0].toFloat(), a[1].toFloat(), a[2].toFloat(), a.getOrNull(3)?.toIntOrNull() ?: 0)
                P.FLING -> RenderService.instance?.fling(a[0].toFloat(), a[1].toFloat())
                P.ACK -> RenderService.instance?.onAck(a[0].toIntOrNull() ?: -1)
                P.INTENT -> RenderService.instance?.setIntent(String(e.data))
                P.RECENTER -> RenderService.instance?.recenter()
                P.NAV_REQUEST -> NavRelay.resend(this, e.sourceNodeId)
                P.CAMERA -> RenderService.instance?.showPlace(a[0].toDouble(), a[1].toDouble())
            }
        } catch (t: Throwable) {
            Log.e(TAG, "handle ${e.path}", t)
        }
    }

    companion object { private const val TAG = "BC/WatchListener" }
}
