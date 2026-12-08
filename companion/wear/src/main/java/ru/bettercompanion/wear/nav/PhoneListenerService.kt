package ru.bettercompanion.wear.nav

import android.content.Intent
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import ru.bettercompanion.wear.MainActivity
import ru.bettercompanion.wear.map.WorldPoint

class PhoneListenerService : WearableListenerService() {

    override fun onMessageReceived(event: MessageEvent) {
        val path = event.path
        val text = { String(event.data, Charsets.UTF_8) }
        Log.v(TAG, "← $path (${event.data.size} B)")
        try {
            when {
                path == Protocol.START_ACTIVITY -> {
                    PhoneLink.peerId = event.sourceNodeId
                    val m = Maneuver.fromJson(text())
                    m?.let { NavState.setManeuver(it) }
                    NavNotification.show(this, m)
                    MainActivity.launch(this)
                }
                path == Protocol.MANEUVER -> {
                    PhoneLink.peerId = event.sourceNodeId
                    val m = Maneuver.fromJson(text()) ?: return
                    val prev = NavState.maneuver
                    NavState.setManeuver(m)
                    if (prev?.headline != m.headline) NavNotification.show(this, m)
                    if (prev != null && prev.iconKey != m.iconKey) buzz(short = true)
                }
                path == Protocol.STOP_ACTIVITY -> { NavState.stop(); NavNotification.hide(this) }
                path == Protocol.BUZZ -> buzz(short = false)
                path == Protocol.PING -> PhoneLink.send(this, Protocol.PONG)
                path == Protocol.API_VERSION_REQUEST -> PhoneLink.send(this, Protocol.API_VERSION, Protocol.MY_V3_VERSION)
                path == Protocol.API_VERSION -> NavState.phoneApiVersion = text()
                // Мы не запрашиваем картинки; если 2GIS всё же шлёт — отписываемся.
                path.startsWith(Protocol.MAP_PUT) -> PhoneLink.send(this, Protocol.MAP_CANCEL)
                path == Protocol.V4_LOCATION -> parseLocation(text())
                path == Protocol.V4_ROUTE -> {
                    // setprop log.tag.BC_RouteDump DEBUG — полилиния в лог (взять точки маршрута для теста)
                    if (Log.isLoggable("BC_RouteDump", Log.DEBUG)) Log.d("BC_RouteDump", text())
                    NavState.setRoute(Polyline.decode(text()).map { WorldPoint.of(it.first, it.second) })
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "onMessageReceived $path", t)
        }
    }

    private fun parseLocation(s: String) {
        val p = s.split(',')
        if (p.size < 5) return
        NavState.setPhoneLocation(
            p[0].toDouble(), p[1].toDouble(),
            p[2].toFloatOrNull(), p[3].toFloatOrNull(), p[4].toFloatOrNull() ?: 0f,
        )
    }

    private fun buzz(short: Boolean) {
        val v = getSystemService(Vibrator::class.java) ?: return
        v.vibrate(
            if (short) VibrationEffect.createOneShot(120, VibrationEffect.DEFAULT_AMPLITUDE)
            else VibrationEffect.createWaveform(longArrayOf(0, 200, 120, 200), -1)
        )
    }

    companion object {
        private const val TAG = "BC/PhoneListener"
    }
}

/** Google encoded polyline с настраиваемой точностью (по умолчанию 1e-6). */
object Polyline {
    fun decode(s: String, precision: Double = 1e6): List<Pair<Double, Double>> {
        val out = ArrayList<Pair<Double, Double>>()
        var i = 0; var lat = 0L; var lon = 0L
        fun next(): Long {
            var result = 0L; var shift = 0
            while (true) {
                val b = s[i++].code - 63
                result = result or ((b and 0x1f).toLong() shl shift)
                shift += 5
                if (b < 0x20) break
            }
            return if (result and 1L != 0L) (result shr 1).inv() else result shr 1
        }
        while (i < s.length) {
            lat += next(); lon += next()
            out += (lat / precision) to (lon / precision)
        }
        return out
    }
}
