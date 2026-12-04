package ru.bettercompanion.wear.nav

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import ru.bettercompanion.wear.map.WorldPoint

/** Текущий манёвр из уведомления 2GIS (JSON = extras навигационного уведомления). */
data class Maneuver(
    val iconKey: String,
    /** Первая строка: «10 m — Kremlovsky drive». */
    val headline: String,
    /** Остальное: «Some place», время прибытия и т.п. */
    val details: String,
    val progress: Int?,
    val buttons: List<String>,
) {
    companion object {
        fun fromJson(json: String): Maneuver? = try {
            val o = JSONObject(json)
            fun s(k: String) = o.optString(k, "").takeIf { it.isNotBlank() && it != "null" }
            val text = s("WearableText") ?: s("LongText") ?: s("WearableTextNoCounters") ?: ""
            val title = s("WearableTitle") ?: s("Title")
            val lines = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
            val headline = lines.firstOrNull() ?: title ?: ""
            val place = if (lines.size > 1) lines.drop(1) else listOfNotNull(title?.takeIf { it != headline })
            // "15 min · 1.1 km · Some place" → "15 min · 1.1 km" (место уже есть выше); "Arrival at 23:57"
            val summary = s("LongCustomText")?.split(" · ")?.let { p ->
                p.filter { part -> place.none { it.equals(part.trim(), ignoreCase = true) } }.joinToString(" · ")
            }
            val details = (place + listOfNotNull(summary?.takeIf { it.isNotBlank() }, s("Subtext")))
                .joinToString("\n")
            val buttons = (0..3).mapNotNull { i -> s("Button${i}ShortCaption") ?: s("Button${i}Caption") }
            Maneuver(
                iconKey = normalizeIconKey(s("ImageKey")),
                headline = headline,
                details = details,
                progress = s("Progress")?.toIntOrNull(),
                buttons = buttons,
            )
        } catch (t: Throwable) {
            null
        }

        /** Как в оригинальном компаньоне: "…/crossroad-left.svg @ 2x" → "crossroad_left". */
        fun normalizeIconKey(key: String?): String {
            if (key.isNullOrBlank() || key == "default") return "default_maneuver_icon"
            return key.lowercase().substringAfterLast('/').substringBefore(" @ ")
                .removeSuffix(".svg").removeSuffix(".png").replace('-', '_')
        }
    }
}

/** Состояние навигации на часах. Все колбэки — в главном потоке. */
object NavState {
    interface Listener {
        fun onManeuver(m: Maneuver?) {}
        fun onNavigationActive(active: Boolean) {}
        fun onPhoneLocation(lat: Double, lon: Double, bearing: Float?, speed: Float?, accuracy: Float) {}
        fun onRoute(points: List<WorldPoint>) {}
    }

    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableListOf<Listener>()

    var maneuver: Maneuver? = null; private set
    var active = false; private set
    var route: List<WorldPoint> = emptyList(); private set
    var phoneApiVersion: String? = null
    /** true, если телефон присылает позицию сам (патченный 2GIS, протокол v4). */
    var phoneSendsLocation = false; private set

    fun addListener(l: Listener) = main.post {
        listeners += l
        l.onNavigationActive(active); l.onManeuver(maneuver); if (route.isNotEmpty()) l.onRoute(route)
    }

    fun removeListener(l: Listener) = main.post { listeners -= l }

    fun setManeuver(m: Maneuver?) = main.post {
        maneuver = m
        if (m != null) active = true
        listeners.forEach { it.onNavigationActive(active); it.onManeuver(m) }
    }

    fun stop() = main.post {
        active = false
        listeners.forEach { it.onNavigationActive(false) }
    }

    fun setPhoneLocation(lat: Double, lon: Double, bearing: Float?, speed: Float?, accuracy: Float) = main.post {
        phoneSendsLocation = true
        listeners.forEach { it.onPhoneLocation(lat, lon, bearing, speed, accuracy) }
    }

    fun setRoute(points: List<WorldPoint>) = main.post {
        route = points
        listeners.forEach { it.onRoute(points) }
    }
}
