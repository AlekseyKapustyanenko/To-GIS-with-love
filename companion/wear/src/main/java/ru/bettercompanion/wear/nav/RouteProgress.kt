package ru.bettercompanion.wear.nav

import ru.bettercompanion.wear.map.WorldPoint
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot

/**
 * Где я на маршруте: проекция позиции на линию делит его на пройденное (не рисуем, как 2GIS) и остаток.
 *
 * Прогресс идёт только вперёд: маршрут может проходить рядом сам с собой (петля, путь «туда и обратно»),
 * поэтому среди отрезков рядом с позицией берём первый после уже пройденного, а не ближайший вообще.
 * Новый маршрут (перестроение) начинает отсчёт заново.
 */
class RouteProgress {
    private var route: List<WorldPoint> = emptyList()
    /** Индекс отрезка (route[seg] → route[seg+1]), на котором стоим. */
    private var seg = 0

    fun setRoute(points: List<WorldPoint>) { route = points; seg = 0 }

    /** Маршрут с точкой «я на линии» и её индекс: [0..split] пройдено, [split..] осталось. */
    class Split(val points: List<WorldPoint>, val split: Int)

    /** Для позиции [me] (точность [accuracyM] м). Позиции нет — весь маршрут впереди. */
    fun split(me: WorldPoint?, accuracyM: Float): Split {
        val r = route
        if (r.size < 2 || me == null) return Split(r, 0)
        // Метров на единицу мира на этой широте (мир = 1 × 1)
        val lat = ru.bettercompanion.wear.map.Mercator.lat(me.y)
        val mPerUnit = EARTH_CIRCUMFERENCE_M * cos(lat * PI / 180.0)
        val near = (NEAR_M + accuracyM.coerceIn(0f, 50f)) / mPerUnit

        var firstNear = -1; var firstNearT = 0.0
        var best = -1; var bestD = Double.MAX_VALUE; var bestT = 0.0
        for (i in seg.coerceAtMost(r.size - 2) until r.size - 1) {
            val a = r[i]; val b = r[i + 1]
            val t = project(me, a, b)
            val d = hypot(a.x + (b.x - a.x) * t - me.x, a.y + (b.y - a.y) * t - me.y)
            if (d < bestD) { bestD = d; best = i; bestT = t }
            if (firstNear < 0 && d <= near) { firstNear = i; firstNearT = t }
            // Нашли отрезок рядом — дальше ищем только продолжение этого же места (соседние отрезки)
            if (firstNear >= 0 && d > near && i > firstNear + 1) break
        }
        val (i, t) = when {
            firstNear >= 0 && best >= firstNear && bestD <= near -> best to bestT   // точнее внутри «окна»
            firstNear >= 0 -> firstNear to firstNearT
            else -> best to bestT // далеко от линии: показываем по ближайшему, но прогресс не фиксируем
        }
        if (firstNear >= 0) seg = i
        val a = r[i]; val b = r[i + 1]
        val head = WorldPoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
        val out = ArrayList<WorldPoint>(r.size + 1)
        for (k in 0..i) out += r[k]
        out += head
        for (k in i + 1 until r.size) out += r[k]
        return Split(out, i + 1)
    }

    private fun project(p: WorldPoint, a: WorldPoint, b: WorldPoint): Double {
        val dx = b.x - a.x; val dy = b.y - a.y
        val l2 = dx * dx + dy * dy
        if (l2 == 0.0) return 0.0
        return (((p.x - a.x) * dx + (p.y - a.y) * dy) / l2).coerceIn(0.0, 1.0)
    }

    companion object {
        private const val EARTH_CIRCUMFERENCE_M = 40_075_016.686
        /** «Рядом с маршрутом»: ширина улицы + погрешность GPS. */
        private const val NEAR_M = 30f
    }
}
