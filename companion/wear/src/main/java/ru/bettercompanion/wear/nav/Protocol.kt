package ru.bettercompanion.wear.nav

/**
 * Пути протокола. v3 — оригинальный протокол 2GIS ↔ компаньон (см. docs/DEVLOG.md, раздел 2).
 * v4 (`/bc/...`) — наше расширение, которое понимает только патченный 2GIS.
 */
object Protocol {
    // ---- v3: телефон → часы
    const val START_ACTIVITY = "/notification/start-activity"
    const val MANEUVER = "/notification/maneuver"
    const val STOP_ACTIVITY = "/notification/stop-activity"
    const val BUZZ = "/notification/buzz"
    const val API_VERSION = "/notification/api_version"
    const val MAP_PUT = "/map/put"

    // ---- v3: часы → телефон
    const val API_VERSION_REQUEST = "/notification/api_version_request"
    const val REPEAT = "/notification/repeat"
    const val TAP = "/notification/tap"
    const val BUTTON_BASE = "/notification/button/" // + 1..3
    const val MAP_CANCEL = "/map/cancel"

    // ---- v3: в обе стороны
    const val PING = "/util/ping"
    const val PONG = "/util/pong"
    const val NOOP = "/util/noop"

    const val MY_V3_VERSION = "3"

    // ---- v4 (патченный 2GIS): телефон → часы
    /** Позиция: "lat,lon,bearing|-,speed|-,accuracy,timeMs" (UTF-8). */
    const val V4_LOCATION = "/bc/location"
    /** Геометрия маршрута: encoded polyline (precision 1e-6), UTF-8. Пусто = маршрута нет. */
    const val V4_ROUTE = "/bc/route"
}
