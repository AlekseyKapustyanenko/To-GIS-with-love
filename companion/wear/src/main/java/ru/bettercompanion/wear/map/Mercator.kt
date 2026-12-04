package ru.bettercompanion.wear.map

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin

/** Web Mercator в нормализованных координатах мира: x,y ∈ [0,1), (0,0) — северо-запад. */
object Mercator {
    fun x(lon: Double): Double = (lon + 180.0) / 360.0

    fun y(lat: Double): Double {
        val s = sin(lat * PI / 180.0).coerceIn(-0.9999, 0.9999)
        return 0.5 - ln((1 + s) / (1 - s)) / (4 * PI)
    }

    fun lon(x: Double): Double = x * 360.0 - 180.0

    fun lat(y: Double): Double = (2 * atan(exp((0.5 - y) * 2 * PI)) - PI / 2) * 180.0 / PI
}

/** Точка в нормализованных координатах мира. */
data class WorldPoint(val x: Double, val y: Double) {
    companion object {
        fun of(lat: Double, lon: Double) = WorldPoint(Mercator.x(lon), Mercator.y(lat))
    }
}
