package ru.bettercompanion.wear.map

import android.util.Log
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan
import kotlin.math.PI

/**
 * Предзагрузка тайлов, пока есть сеть (вариант 1): вокруг позиции, вперёд по направлению движения
 * и вдоль маршрута (если он известен). Потом карта работает и без связи.
 */
class TilePrefetcher(private val cache: TileCache) {

    private var lastLat = Double.NaN
    private var lastLon = Double.NaN
    private var routeHash = 0

    /** Уровни и радиусы (м): чем крупнее масштаб, тем меньше радиус. */
    private val rings = listOf(13 to 3000.0, 14 to 2000.0, 15 to 1200.0, 16 to 700.0, 17 to 450.0, 18 to 250.0)

    fun onLocation(lat: Double, lon: Double, bearing: Float?) {
        if (!lastLat.isNaN() && distanceM(lat, lon, lastLat, lastLon) < MOVE_M) return
        lastLat = lat; lastLon = lon
        // Центр смещаем вперёд по курсу: туда, куда идём, нужнее
        val (clat, clon) = if (bearing != null) offset(lat, lon, bearing.toDouble(), 300.0) else lat to lon
        var n = 0
        // Сначала крупные (дешёвые) уровни — быстрый базовый офлайн
        for ((z, r) in rings) n += area(clat, clon, z, r)
        Log.i(TAG, "prefetch around $lat,$lon: queued $n, done ${cache.prefetched}")
    }

    fun onRoute(points: List<WorldPoint>) {
        val h = points.hashCode()
        if (points.isEmpty() || h == routeHash) return
        routeHash = h
        var n = 0
        for (z in listOf(14, 16, 17)) {
            val r = if (z >= 17) 150.0 else 300.0
            var prev: WorldPoint? = null
            for (p in points) {
                // Точки не чаще чем раз в ~радиус
                if (prev != null && worldDistanceM(prev, p) < r) continue
                prev = p
                n += area(Mercator.lat(p.y), Mercator.lon(p.x), z, r)
            }
        }
        Log.i(TAG, "prefetch along route (${points.size} pts): queued $n")
    }

    private fun area(lat: Double, lon: Double, z: Int, radiusM: Double): Int {
        val n = 1 shl z
        val tileM = EARTH_M * cos(Math.toRadians(lat)) / n
        val k = max(0, (radiusM / tileM).toInt())
        val cx = floor(Mercator.x(lon) * n).toInt()
        val cy = floor(Mercator.y(lat) * n).toInt()
        var c = 0
        for (dx in -k..k) for (dy in -k..k) {
            if (dx * dx + dy * dy > (k + 1) * (k + 1)) continue // круг, а не квадрат
            val x = (cx + dx).mod(n); val y = cy + dy
            if (y < 0 || y >= n) continue
            if (!cache.onDisk(z, x, y)) { cache.prefetch(z, x, y); c++ }
        }
        return c
    }

    companion object {
        private const val TAG = "BC/Prefetch"
        private const val MOVE_M = 250.0
        private const val EARTH_M = 40_075_016.7

        fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1) * cos(Math.toRadians((lat1 + lat2) / 2))
            return 6_371_000.0 * kotlin.math.sqrt(dLat * dLat + dLon * dLon)
        }

        private fun worldDistanceM(a: WorldPoint, b: WorldPoint) =
            distanceM(Mercator.lat(a.y), Mercator.lon(a.x), Mercator.lat(b.y), Mercator.lon(b.x))

        fun offset(lat: Double, lon: Double, bearingDeg: Double, m: Double): Pair<Double, Double> {
            val b = Math.toRadians(bearingDeg)
            val dLat = m * cos(b) / 111_320.0
            val dLon = m * sin(b) / (111_320.0 * cos(Math.toRadians(lat)))
            return (lat + dLat) to (lon + dLon)
        }
    }
}
