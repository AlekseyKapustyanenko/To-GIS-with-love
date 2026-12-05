package ru.bettercompanion.render.wear

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewConfiguration
import ru.bettercompanion.render.common.RenderProtocol as P
import kotlin.math.abs

/**
 * Карта, которую рисует движок 2GIS на телефоне: запуск/остановка трансляции, keep-alive,
 * жесты (с локальным прогнозом в [FrameView]) и состояние «уступили 2GIS».
 * Используется отдельным приложением (RenderActivity) и гибридом.
 */
class PhoneMapController(private val activity: Activity, val view: FrameView) {

    /** Показать/скрыть сообщение (null — скрыть). [tappable] — по тапу повторить запуск. */
    var onMessage: (text: String?, tappable: Boolean) -> Unit = { _, _ -> }
    /** Пользователь сдвинул карту (движок перестал следовать за позицией) / вернул к себе. */
    var onFollowChanged: (follow: Boolean) -> Unit = {}
    /** Долгий тап; по умолчанию — вернуть карту к себе. */
    var onLongPress: (() -> Unit)? = null
    /** Двойной тап; не задан — приблизить. */
    var onDoubleTap: (() -> Unit)? = null

    private val h = Handler(Looper.getMainLooper())
    private var gestureId = 0
    private var accDx = 0f; private var accDy = 0f
    private var flushPosted = false
    var running = false; private set
    /** Телефон уступил движок открытому 2GIS — не дёргаем keep-alive'ом до явного тапа. */
    var yielded = false; private set

    init { setupGestures() }

    fun start(force: Boolean = false) {
        running = true
        if (force) yielded = false
        view.clearPending()
        val w = view.width.takeIf { it > 0 } ?: activity.resources.displayMetrics.widthPixels
        val hh = view.height.takeIf { it > 0 } ?: activity.resources.displayMetrics.heightPixels
        Link.send(activity, P.START, P.csv(w, hh, activity.resources.displayMetrics.densityDpi, 0, 12, if (force) 1 else 0))
        h.removeCallbacks(keepAlive); h.postDelayed(keepAlive, 3000)
    }

    fun stop() {
        if (!running) return
        running = false
        h.removeCallbacks(keepAlive)
        Link.send(activity, P.STOP, ByteArray(0))
    }

    fun retry() { onMessage("Открываю карту…", false); start(force = true) }

    /** START идемпотентен на телефоне — повторяем, если связь/сервис отвалились. */
    private val keepAlive = object : Runnable {
        override fun run() {
            if (!running) return
            if (!yielded && SystemClock.elapsedRealtime() - Link.lastFrameAt > 4000) start()
            h.postDelayed(this, 3000)
        }
    }

    private val latLog = android.util.Log.isLoggable("BC_Lat", android.util.Log.DEBUG)

    fun onFrame(bitmap: android.graphics.Bitmap, gid: Int, cam: FrameCam? = null) {
        if (latLog) android.util.Log.d("BC_Lat", "frame gid=$gid t=${SystemClock.elapsedRealtime()}")
        if (yielded || !running) return
        onMessage(null, false)
        if (cam != null) lastCam = cam
        view.setFrame(bitmap, gid, cam)
    }

    /** Камера движка последнего кадра — по ней знаем текущий масштаб. */
    private var lastCam: FrameCam? = null

    fun onStatus(text: String) {
        yielded = text.contains("Нажмите")
        if (yielded || Link.frames == 0 || text.startsWith("Нет") || text.startsWith("На телефоне")) onMessage(text, yielded)
    }

    // ------------------------------------------------------------------ жесты

    private fun flushScroll() {
        flushPosted = false
        if (accDx == 0f && accDy == 0f) return
        val id = ++gestureId
        onFollowChanged(false)
        // Жест — в экранных координатах; кадр на экране может быть повёрнут
        val v = view.toFrameVec(accDx, accDy)
        view.addScroll(id, v[0], v[1])
        Link.send(activity, P.SCROLL, "${v[0]},${v[1]},$id".toByteArray())
        accDx = 0f; accDy = 0f
    }

    fun scale(sx: Float, sy: Float, f: Float) {
        flushScroll()
        val fp = view.toFramePoint(sx, sy); val fx = fp[0]; val fy = fp[1]
        val id = ++gestureId
        if (latLog) android.util.Log.d("BC_Lat", "gesture id=$id t=${SystemClock.elapsedRealtime()}")
        // На пределе масштаба не предсказываем: движок жест проигнорирует, и карта отпрыгнет назад
        val blocked = (f > 1f && Link.zoomLimits and 1 != 0) || (f < 1f && Link.zoomLimits and 2 != 0)
        if (!blocked) view.addScale(id, fx, fy, f)
        Link.send(activity, P.SCALE, "$fx,$fy,$f,$id".toByteArray())
    }

    /**
     * «Где я» движка; [resetZoom] — заодно вернуть масштаб [HOME_ZOOM] (сам движок при «Где я» масштаб не меняет).
     * Карта крупнее этого масштаба — сначала отдаляемся, потом «Где я»; мельче — сначала «Где я», потом приближаемся.
     * Масштаб у движка применяется сразу, а «Где я» — анимация: вторую команду шлём, пока первая доигрывает.
     */
    fun recenter(resetZoom: Boolean = false) {
        val cam = lastCam
        val zoom = if (resetZoom) HOME_ZOOM else null
        android.util.Log.d("BC/PhoneMap", "recenter: zoom ${cam?.zoom} -> $zoom")
        val dz = if (zoom != null && cam != null) (zoom - cam.zoom).coerceIn(-12.0, 12.0) else 0.0
        val zoomToTarget = { scale(view.width / 2f, view.height / 2f, Math.pow(2.0, dz).toFloat()) }
        val where = {
            view.clearPending()
            onFollowChanged(true)
            Link.send(activity, P.RECENTER, ByteArray(0))
        }
        when {
            abs(dz) <= 0.05 -> where()
            dz < 0 -> { zoomToTarget(); h.postDelayed(where, RECENTER_GAP_MS) }
            else -> { where(); h.postDelayed(zoomToTarget, RECENTER_GAP_MS) }
        }
    }

    /** Колёсико/безель. true — событие обработано. */
    fun onRotary(e: MotionEvent): Boolean {
        if (e.action != MotionEvent.ACTION_SCROLL || !e.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) return false
        // Как в тайловом компаньоне: щелчок безеля Galaxy Watch ≈ пол-уровня зума (×1,41)
        val k = ViewConfiguration.get(activity).scaledVerticalScrollFactor
        val levels = -e.getAxisValue(MotionEvent.AXIS_SCROLL) * k / (128f * activity.resources.displayMetrics.density)
        scale(view.width / 2f, view.height / 2f, Math.pow(2.0, levels.toDouble().coerceIn(-1.0, 1.0)).toFloat())
        return true
    }

    private fun setupGestures() {
        val gd = GestureDetector(activity, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                accDx += dx; accDy += dy
                if (!flushPosted) { flushPosted = true; h.postDelayed({ flushScroll() }, 40) }
                return true
            }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                flushScroll()
                onFollowChanged(false)
                val v = view.toFrameVec(vx, vy)
                Link.send(activity, P.FLING, P.csv(v[0], v[1]))
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean { onDoubleTap?.invoke() ?: scale(e.x, e.y, 2f); return true }
            override fun onLongPress(e: MotionEvent) {
                onLongPress?.invoke() ?: recenter()
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }
        })
        var pinchF = 1f
        val sd = ScaleGestureDetector(activity, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                pinchF *= d.scaleFactor
                if (abs(pinchF - 1f) > 0.04f) { scale(d.focusX, d.focusY, pinchF); pinchF = 1f }
                return true
            }
        })
        view.setOnTouchListener { _, e -> sd.onTouchEvent(e); if (!sd.isInProgress) gd.onTouchEvent(e); true }
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        view.setOnGenericMotionListener { _, e -> onRotary(e) }
    }

    companion object {
        /** Пауза между масштабом и «Где я» при возврате домой (подобрана на эмуляторе). */
        private const val RECENTER_GAP_MS = 350L
        /**
         * Масштаб «несколько кварталов» в единицах камеры движка — с ним движок открывает карту при первом запуске
         * (2GIS 7.32, эмулятор). Сам движок помнит масштаб между запусками, поэтому берём константу, а не первый кадр.
         */
        const val HOME_ZOOM = 16.86
    }
}
