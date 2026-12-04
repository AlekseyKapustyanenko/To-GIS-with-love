package ru.bettercompanion.render.wear

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tan

/**
 * Камера движка 2GIS, которой нарисован кадр (приходит с кадром от пропатченного 2GIS).
 * Проекция — Web Mercator: мир = 256·2^zoom dp, центр камеры — в центре кадра.
 * Наклон (у движка Android Auto ~6°) не учитываем: ошибка у края кадра — единицы пикселей.
 */
data class FrameCam(val lat: Double, val lon: Double, val zoom: Double, val tilt: Double, val bearing: Double) {
    private val cx = mx(lon)
    private val cy = my(lat)
    private val rad = Math.toRadians(-bearing)
    private val cosB = cos(rad)
    private val sinB = sin(rad)

    /** Гео → пиксели кадра [w]×[h] при плотности [density] (dpi/160, как передано движку). Пишет в out[i], out[i+1]. */
    fun project(lat: Double, lon: Double, w: Int, h: Int, density: Float, out: FloatArray, i: Int) {
        val s = 256.0 * 2.0.pow(zoom) * density
        var dx = mx(lon) - cx
        if (dx > 0.5) dx -= 1.0 else if (dx < -0.5) dx += 1.0
        val x = dx * s
        val y = (my(lat) - cy) * s
        out[i] = (w / 2.0 + x * cosB - y * sinB).toFloat()
        out[i + 1] = (h / 2.0 + x * sinB + y * cosB).toFloat()
    }

    companion object {
        fun mx(lon: Double) = (lon + 180.0) / 360.0
        fun my(lat: Double): Double {
            val r = Math.toRadians(lat.coerceIn(-85.0, 85.0))
            return (1.0 - ln(tan(r) + 1.0 / cos(r)) / PI) / 2.0
        }

        fun parse(s: String?): FrameCam? {
            val v = s?.split(',')?.mapNotNull { it.toDoubleOrNull() } ?: return null
            if (v.size != 5) return null
            return FrameCam(v[0], v[1], v[2], v[3], v[4])
        }
    }
}
