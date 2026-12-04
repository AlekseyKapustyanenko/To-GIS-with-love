package ru.bettercompanion.render.wear

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable

/** Связь с телефонным приложением ru.bettercompanion.render. Колбэки UI — в главном потоке. */
object Link {
    interface Listener {
        fun onFrame(bitmap: Bitmap, gid: Int) {}
        /** То же с камерой движка, которой нарисован кадр (null — телефон её не знает). */
        fun onFrame(bitmap: Bitmap, gid: Int, cam: FrameCam?) = onFrame(bitmap, gid)
        fun onStatus(text: String) {}
        fun onTrip(json: String) {}
        /** Навигация основного 2GIS (из его уведомления на телефоне), см. RenderProtocol.NAV. */
        fun onNav(json: String) {}
        fun onNavIcon(icon: Bitmap) {}
    }

    private const val TAG = "BC/RWLink"
    private val main = Handler(Looper.getMainLooper())
    @Volatile var listener: Listener? = null
    @Volatile var phoneNode: String? = null
    @Volatile var lastFrameAt = 0L; private set
    @Volatile var frames = 0; private set
    /** id последнего жеста, уже применённого телефоном к присланному кадру. */
    @Volatile var lastAppliedGesture = 0
    @Volatile var lastSeq = 0
    /** Движок упёрся в предел масштаба: 1 — приближать некуда, 2 — отдалять некуда. */
    @Volatile var zoomLimits = 0
    @Volatile var bytes = 0L; private set

    fun onFrame(b: Bitmap, size: Int, gid: Int, cam: FrameCam? = null) {
        lastFrameAt = android.os.SystemClock.elapsedRealtime(); frames++; bytes += size
        main.post { listener?.onFrame(b, gid, cam) }
    }
    fun onStatus(s: String) = main.post { listener?.onStatus(s) }
    fun onTrip(s: String) = main.post { listener?.onTrip(s) }
    @Volatile var lastNav: String? = null; private set
    @Volatile var lastNavIcon: Bitmap? = null; private set
    fun onNav(s: String) { lastNav = s; main.post { listener?.onNav(s) } }
    fun onNavIcon(b: Bitmap) { lastNavIcon = b; main.post { listener?.onNavIcon(b) } }

    /** Отправить телефону; если нода ещё не известна — ищем по capability. */
    fun send(ctx: Context, path: String, data: ByteArray, node: String? = phoneNode) {
        val app = ctx.applicationContext
        if (node != null) {
            Wearable.getMessageClient(app).sendMessage(node, path, data)
                .addOnFailureListener { Log.w(TAG, "send $path: $it") }
            return
        }
        Wearable.getCapabilityClient(app).getCapability("bc_render_phone", CapabilityClient.FILTER_REACHABLE)
            .addOnSuccessListener { info ->
                val n = info.nodes.firstOrNull { it.isNearby } ?: info.nodes.firstOrNull()
                if (n == null) { onStatus("На телефоне нет 2GIS с картой для часов (пропатченный 2GIS или «To GIS with love · телефон»)"); return@addOnSuccessListener }
                phoneNode = n.id
                send(app, path, data, n.id)
            }
            .addOnFailureListener { onStatus("Нет связи с телефоном") }
    }
}
