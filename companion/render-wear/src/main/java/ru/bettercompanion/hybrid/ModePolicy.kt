package ru.bettercompanion.hybrid

/**
 * Какой картой пользоваться сейчас.
 *  - TILES: растровые тайлы 2GIS качаются на часы (интернет часов или через телефон по Bluetooth),
 *    зум/сдвиг мгновенные и локальные, есть кэш и предзагрузка — почти ничего не гоняем по Bluetooth.
 *  - PHONE: карту рисует движок 2GIS на телефоне (векторная, с POI и пробками, работает на офлайн-данных
 *    2GIS), на часы идут JPEG-кадры — дороже по батарее и Bluetooth, зато не нужен интернет.
 */
enum class Mode { TILES, PHONE }

enum class Choice { AUTO, TILES, PHONE }

data class Situation(
    val choice: Choice,
    /** 2GIS на телефоне ведёт по маршруту — движок Android Auto запускать нельзя (он закроет 2GIS). */
    val navActive: Boolean,
    /** У часов есть рабочая сеть (своя или через телефон) и тайлы не падают. */
    val online: Boolean,
    /** Доля видимых тайлов, которых нет ни в кэше, ни в запасных уровнях. */
    val missingTiles: Float,
    /** Телефон с приложением на связи. */
    val phoneReachable: Boolean,
    /** Движок на телефоне недоступен: уступили открытому 2GIS, ошибка запуска. */
    val phoneEngineBlocked: Boolean,
)

data class Decision(val mode: Mode, val reason: String)

class ModePolicy(private val minSwitchIntervalMs: Long = 5_000) {
    private var current: Decision? = null
    private var switchedAt = Long.MIN_VALUE / 2

    fun decide(s: Situation, now: Long): Decision {
        val want = wanted(s)
        val cur = current
        if (cur == null || s.choice != Choice.AUTO) return set(want, now)
        if (want.mode == cur.mode) { current = want; return want }
        // Автопереключение не чаще раза в 5 с — сеть «мигает», а запуск движка дорогой
        if (now - switchedAt < minSwitchIntervalMs) return cur
        return set(want, now)
    }

    private fun set(d: Decision, now: Long): Decision {
        if (current?.mode != d.mode) switchedAt = now
        current = d; return d
    }

    private fun wanted(s: Situation): Decision = when (s.choice) {
        Choice.TILES -> Decision(Mode.TILES, "вручную: тайлы")
        Choice.PHONE -> Decision(Mode.PHONE, "вручную: карта с телефона")
        Choice.AUTO -> when {
            s.navActive -> Decision(Mode.TILES, "идёт маршрут 2GIS")
            !s.phoneReachable -> Decision(Mode.TILES, "нет телефона")
            s.phoneEngineBlocked -> Decision(Mode.TILES, "2GIS открыт на телефоне")
            !s.online && s.missingTiles > 0.25f -> Decision(Mode.PHONE, "нет интернета — офлайн-карта 2GIS")
            else -> Decision(Mode.TILES, if (s.online) "онлайн" else "офлайн, тайлы из кэша")
        }
    }
}
