package ru.bettercompanion.render.common

/**
 * Протокол «рендер на телефоне» (пара приложений ru.bettercompanion.render на телефоне и часах).
 * Телефон рисует карту движком Android Auto из 2GIS (работает и офлайн), часы показывают кадры
 * и пересылают жесты. Все текстовые полезные нагрузки — UTF-8, числа через запятую.
 */
object RenderProtocol {
    // ---------- часы → телефон
    /** "width,height,dpi,dark(0|1),maxFps" — начать трансляцию. */
    const val START = "/r/start"
    const val STOP = "/r/stop"
    /** "dx,dy" — сдвиг карты в пикселях кадра (как onScroll в Android Auto). */
    const val SCROLL = "/r/scroll"
    /** "focusX,focusY,factor" — масштаб относительно точки кадра. */
    const val SCALE = "/r/scale"
    /** "vx,vy" — инерция, px/с. */
    const val FLING = "/r/fling"
    /** "seq" — кадр получен и показан (управление потоком). */
    const val ACK = "/r/ack"
    /** Вернуть камеру к себе (повторно отдаёт поверхность движку — он центрируется на позиции). */
    const val RECENTER = "/r/recenter"
    /** URI для движка (geo:…, dgis://…) — поиск/маршрут средствами 2GIS. */
    const val INTENT = "/r/intent"
    /** Прислать текущее состояние навигации 2GIS (часы только что открылись). */
    const val NAV_REQUEST = "/r/navreq"
    /** "lat,lon" — показать на карте движка это место (переход из режима тайлов). */
    const val CAMERA = "/r/camera"

    // ---------- телефон → часы
    /** Путь "/r/frame/<seq>", данные — JPEG. */
    const val FRAME_PREFIX = "/r/frame/"
    /** JSON из ICarServiceCallback.updateTrip (манёвр, дистанции, ETA). */
    const val TRIP = "/r/trip"
    /** Текст состояния/ошибки для показа на часах. */
    const val STATUS = "/r/status"
    /**
     * Навигация основного 2GIS, считанная из его уведомления (2GIS не патчится и не переподписывается):
     * JSON {"active":bool, "text":"150 m\nSome place", "progress":0..100, "extra":["10 min","02:59",…]}.
     */
    const val NAV = "/r/nav"
    /** PNG иконки манёвра (largeIcon уведомления), шлётся только при смене. */
    const val NAV_ICON = "/r/navicon"
    /** capability приложения на часах. */
    const val WATCH_CAPABILITY = "bc_render_watch"

    fun csv(vararg v: Number) = v.joinToString(",").toByteArray()
    fun parse(data: ByteArray): List<String> = String(data, Charsets.UTF_8).split(',')
}
