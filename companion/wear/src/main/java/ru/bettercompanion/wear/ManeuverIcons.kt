package ru.bettercompanion.wear

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable

/**
 * Иконка манёвра по ключу 2GIS (ImageKey из уведомления, уже нормализованный: "crossroad_left", "ringroad_right_90",
 * "metro_moscow_5_notification" …). Ресурсы 2GIS не используются: свои векторы (tools/icons/gen_icons.py,
 * Material Symbols Apache-2.0 + нарисованные круговые развязки) и значки линий метро, которые рисуются кодом.
 */
object ManeuverIcons {

    fun get(ctx: Context, rawKey: String): Drawable {
        val key = rawKey.removeSuffix("_notification")
        metroBadge(key)?.let { return it }
        val name = resName(key)
        @Suppress("DiscouragedApi")
        val id = ctx.resources.getIdentifier(name, "drawable", ctx.packageName)
        return ctx.getDrawable(if (id != 0) id else R.drawable.ic_m_navigation)!!
    }

    private fun resName(k: String): String {
        Regex("""ringroad_(leftside_)?(left|right)_(\d+)""").matchEntire(k)?.let { m ->
            val n = m.groupValues[3].toInt().coerceIn(45, 360)
            val snapped = ((n + 22) / 45 * 45).coerceIn(45, 360)
            return "ic_ring_${m.groupValues[1]}${m.groupValues[2]}_$snapped"
        }
        val left = k.contains("leftside")
        return "ic_m_" + when {
            k == "ringroad_forward" || k == "ringroad_leftside_forward" -> return "ic_ring_${if (left) "leftside_left" else "right"}_180"
            k == "ringroad_backward" || k == "ringroad_leftside_backward" -> return "ic_ring_${if (left) "leftside_left" else "right"}_360"
            k.startsWith("ringroad") || k == "torus" || k == "route_search_torus" -> if (left) "roundabout_left" else "roundabout_right"
            k == "left_ring_exit" -> "ramp_left"
            k == "right_ring_exit" -> "ramp_right"
            k == "crossroad_straight" || k == "arrow_to_up" -> "straight"
            k == "crossroad_left" -> "turn_left"
            k == "crossroad_right" -> "turn_right"
            k == "crossroad_slightly_left" -> "turn_slight_left"
            k == "crossroad_slightly_right" -> "turn_slight_right"
            k == "crossroad_sharply_left" -> "turn_sharp_left"
            k == "crossroad_sharply_right" -> "turn_sharp_right"
            k == "crossroad_keep_left" -> "fork_left"
            k == "crossroad_keep_right" -> "fork_right"
            k == "crossroad_uturn" || k.startsWith("turn_over") -> if (k.endsWith("right_hand")) "u_turn_right" else "u_turn_left"
            k.startsWith("finish") || k == "to" || k == "route_search_to" -> "sports_score"
            k == "start" || k == "starta" || k == "from" || k == "route_search_from" -> "trip_origin"
            k == "intermediatepoint" -> "location_on"
            k.startsWith("stairs") -> "stairs"
            k == "walkway" || k.startsWith("ped_") || k.contains("pedestrian") -> "directions_walk"
            k == "bicycle" -> "directions_bike"
            k.contains("taxi") -> "local_taxi"
            k == "shuttle_bus" -> "airport_shuttle"
            k.contains("bus") -> "directions_bus"
            k == "tram" || k == "light_rail" -> "tram"
            k == "monorail" -> "monorail"
            k == "funicular_railway" -> "funicular"
            k == "cable_car" -> "gondola_lift"
            k == "river_transport" -> "directions_boat"
            k == "suburban_train" || k == "aeroexpress" || k == "mcd" -> "train"
            k == "railway" -> "directions_railway"
            k.contains("metro") || k == "premetro" || k == "mcc" -> "subway"
            k == "change" || k == "many_transport_card" || k == "combined" -> "swap_horiz"
            k == "exit" -> "logout"
            k.startsWith("toll") -> "toll"
            k.contains("truck") -> "local_shipping"
            k.contains("warning") || k.contains("crash") || k.contains("impediment") || k == "bad_road" -> "warning"
            else -> "navigation"
        }
    }

    // ------------------------------------------------------------------ значки линий метро

    // Цвета линий — общеизвестные (схемы метро), номер/буква линии пишется текстом.
    private val MOSCOW = mapOf(
        "1" to 0xFFE42313, "2" to 0xFF4BAF4F, "3" to 0xFF0072BA, "4" to 0xFF1EBCEF, "4a" to 0xFF1EBCEF,
        "5" to 0xFF894E35, "6" to 0xFFF58631, "7" to 0xFF8E479C, "8" to 0xFFFFCB31, "8a" to 0xFFFFCB31,
        "9" to 0xFFA1A2A3, "10" to 0xFFB3D445, "11" to 0xFF79CDCD, "11a" to 0xFF79CDCD, "12" to 0xFFACBFE1,
        "13" to 0xFF2C87C5, "14" to 0xFFE42313, "15" to 0xFFDE64A1, "mcc" to 0xFFE42313,
        "d1" to 0xFFF6A600, "d2" to 0xFFE74280, "d3" to 0xFFE95B0C, "d4" to 0xFF40B280, "d5" to 0xFF78B72B,
    )
    private val SPB = mapOf("1" to 0xFFD6083B, "2" to 0xFF0078C9, "3" to 0xFF009A49, "4" to 0xFFEA7125, "5" to 0xFF702785)
    private val KIEV = mapOf("m1" to 0xFFE4202E, "m2" to 0xFF0072BC, "m3" to 0xFF009E49)

    private fun metroBadge(k: String): Drawable? {
        val m = Regex("""metro_(moscow|spb|kiev)_([a-z0-9]+)""").matchEntire(k) ?: return null
        val line = m.groupValues[2]
        val color = when (m.groupValues[1]) {
            "moscow" -> MOSCOW[line]; "spb" -> SPB[line]; else -> KIEV[line]
        } ?: return null
        val text = when (line) { "mcc" -> "МЦК"; "m1", "m2", "m3" -> line.drop(1); else -> line.uppercase() }
        return Badge(color.toInt(), text)
    }

    private class Badge(private val color: Int, private val text: String) : Drawable() {
        private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = this@Badge.color }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; this.color = Color.WHITE }
        private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
            // На светлых линиях (жёлтая, голубая…) — тёмный текст
            val lum = 0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)
            this.color = if (lum > 170) Color.rgb(0x20, 0x20, 0x20) else Color.WHITE
        }

        override fun draw(c: Canvas) {
            val b = bounds
            val r = minOf(b.width(), b.height()) / 2f * 0.92f
            val cx = b.exactCenterX(); val cy = b.exactCenterY()
            ring.strokeWidth = r * 0.12f
            c.drawCircle(cx, cy, r, bg); c.drawCircle(cx, cy, r - ring.strokeWidth / 2, ring)
            tp.textSize = r * when (text.length) { 1 -> 1.15f; 2 -> 0.95f; else -> 0.68f }
            c.drawText(text, cx, cy - (tp.descent() + tp.ascent()) / 2, tp)
        }

        override fun setAlpha(alpha: Int) { bg.alpha = alpha; tp.alpha = alpha; ring.alpha = alpha }
        override fun setColorFilter(cf: ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}
