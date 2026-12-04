package ru.bettercompanion.render.wear

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.view.View

/**
 * Показывает кадр с телефона. Пока жест не отразился в новом кадре, кадр сдвигается/масштабируется
 * локально (оптимистично), чтобы карта «прилипала» к пальцу несмотря на задержку Bluetooth.
 * Координаты кадра совпадают с координатами view (кадр запрашивается в размер экрана).
 */
class FrameView(ctx: Context) : View(ctx) {
    private var frame: Bitmap? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private data class Op(val id: Int, val m: Matrix, val isScale: Boolean, val at: Long = android.os.SystemClock.elapsedRealtime())
    private val pending = ArrayList<Op>()
    private val tmp = Matrix()
    /** Кадр, отложенный до подтверждения масштаба (см. [setFrame]). */
    private var deferred: Bitmap? = null; private var deferredGid = 0; private var deferredCam: FrameCam? = null
    /** Камера, которой нарисован показанный кадр (оверлеи рисуем только при ней). */
    private var cam: FrameCam? = null

    // ---------- оверлеи поверх кадра движка: линия маршрута и «я» со стрелкой компаса
    private var routeLat = DoubleArray(0); private var routeLon = DoubleArray(0)
    private var meLat = Double.NaN; private var meLon = Double.NaN
    private var meHeading: Float? = null
    private var pts = FloatArray(0)
    private val path = Path()
    private val d = resources.displayMetrics.density
    private val routePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        color = Color.rgb(0x1B, 0xA1, 0x36); strokeWidth = 7f * d
    }
    private val routeCasing = Paint(routePaint).apply { color = Color.WHITE; strokeWidth = 10f * d }
    private val mePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x1E, 0x6F, 0xF0) }
    private val meRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 3 * d }
    private val arrow = Path()

    /** Карта вращается вместе со мной (по компасу): кадр поворачиваем здесь, движок рисует север сверху. */
    var rotateWithHeading = false
        set(v) { field = v; invalidate() }
    /** Текущий угол поворота кадра на экране, градусы (плавно догоняет цель). */
    var screenRotation = 0f; private set

    /** Вектор жеста с экрана → в координаты кадра (обратный поворот). */
    fun toFrameVec(dx: Float, dy: Float): FloatArray {
        val r = Math.toRadians(-screenRotation.toDouble()); val c = Math.cos(r).toFloat(); val s = Math.sin(r).toFloat()
        return floatArrayOf(dx * c - dy * s, dx * s + dy * c)
    }
    fun toFramePoint(x: Float, y: Float): FloatArray {
        val v = toFrameVec(x - width / 2f, y - height / 2f)
        return floatArrayOf(width / 2f + v[0], height / 2f + v[1])
    }

    fun setRoute(lat: DoubleArray, lon: DoubleArray) { routeLat = lat; routeLon = lon; invalidate() }
    fun setMe(lat: Double, lon: Double) { meLat = lat; meLon = lon; invalidate() }
    fun setHeading(deg: Float?) {
        val old = meHeading; meHeading = deg
        val step = if (rotateWithHeading) 0.4f else 1.5f
        if (old == null || deg == null || Math.abs(((deg - old + 540f) % 360f) - 180f) > step) invalidate()
    }

    init { setBackgroundColor(Color.rgb(0xF2, 0xEF, 0xE6)) }

    /**
     * Новый кадр, в котором учтены жесты с id <= [appliedGesture].
     * Пока предсказанный зум не подтверждён, кадр без него не показываем: если телефон ошибся на кадр
     * (кадр уже с зумом, а id старый), зум применился бы дважды — карта прыгнула бы и вернулась.
     */
    fun setFrame(b: Bitmap, appliedGesture: Int, frameCam: FrameCam? = null) {
        val now = android.os.SystemClock.elapsedRealtime()
        pending.removeAll { now - it.at > 2500 } // страховка
        if (pending.any { it.isScale && it.id > appliedGesture }) {
            deferred?.takeIf { it !== b && it !== frame }?.recycle()
            deferred = b; deferredGid = appliedGesture; deferredCam = frameCam
            postDelayed(flushDeferred, 2600)
            return
        }
        show(b, appliedGesture, frameCam)
    }

    private val flushDeferred = Runnable { deferred?.let { show(it, deferredGid, deferredCam) } }

    private fun show(b: Bitmap, appliedGesture: Int, frameCam: FrameCam?) {
        removeCallbacks(flushDeferred)
        if (deferred !== b) deferred?.takeIf { it !== frame }?.recycle()
        deferred = null
        frame?.takeIf { it !== b }?.recycle()
        frame = b
        cam = frameCam
        val now = android.os.SystemClock.elapsedRealtime()
        // Прогноз живёт, пока телефон не подтвердил жест; страховка — не дольше 2.5 с
        pending.removeAll { it.id <= appliedGesture || now - it.at > 2500 }
        invalidate()
    }

    fun addScroll(id: Int, dx: Float, dy: Float) {
        pending += Op(id, Matrix().apply { setTranslate(-dx, -dy) }, false); invalidate()
    }

    fun addScale(id: Int, fx: Float, fy: Float, f: Float) {
        pending += Op(id, Matrix().apply { setScale(f, f, fx, fy) }, true); invalidate()
    }

    /** Сбросить прогноз (например, после инерции — её форму мы не знаем). */
    fun clearPending() { pending.clear(); deferred?.let { show(it, deferredGid, deferredCam) }; invalidate() }

    override fun onDraw(c: Canvas) {
        val b = frame ?: return
        // Поворот «по направлению»: круглый экран вписан в квадратный кадр — при любом угле углы не видны
        val h = meHeading
        val target = if (rotateWithHeading && h != null) -(h - (cam?.bearing?.toFloat() ?: 0f)) else 0f
        val dr = ((target - screenRotation + 540f) % 360f) - 180f
        screenRotation = if (Math.abs(dr) < 0.3f) target else screenRotation + dr * 0.25f
        if (screenRotation != target) postInvalidateOnAnimation()
        c.save()
        c.rotate(screenRotation, width / 2f, height / 2f)
        tmp.reset()
        for (op in pending) tmp.postConcat(op.m)
        // Кадр может быть другого размера, чем view — вписываем
        val k = width.toFloat() / b.width
        tmp.preScale(k, k)
        c.drawBitmap(b, tmp, paint)
        if (!android.util.Log.isLoggable("BC_NoOverlay", android.util.Log.DEBUG)) cam?.let { drawOverlays(c, it, b.width, b.height) }
        c.restore()
    }

    /** Точки считаем в пикселях кадра по его камере, затем той же матрицей, что и кадр (прогноз жеста + вписывание). */
    private fun drawOverlays(c: Canvas, cam: FrameCam, fw: Int, fh: Int) {
        val dens = resources.displayMetrics.densityDpi / 160f
        val n = routeLat.size
        if (n > 1) {
            if (pts.size < n * 2) pts = FloatArray(n * 2)
            for (i in 0 until n) cam.project(routeLat[i], routeLon[i], fw, fh, dens, pts, i * 2)
            tmp.mapPoints(pts, 0, pts, 0, n)
            path.reset()
            path.moveTo(pts[0], pts[1])
            for (i in 1 until n) path.lineTo(pts[i * 2], pts[i * 2 + 1])
            c.drawPath(path, routeCasing)
            c.drawPath(path, routePaint)
        }
        if (!meLat.isNaN()) {
            val p = FloatArray(2)
            cam.project(meLat, meLon, fw, fh, dens, p, 0)
            tmp.mapPoints(p)
            val x = p[0]; val y = p[1]
            val h = meHeading
            if (h != null) {
                c.save()
                c.rotate(h - cam.bearing.toFloat(), x, y)
                arrow.reset()
                arrow.moveTo(x, y - 16 * d); arrow.lineTo(x + 10 * d, y + 10 * d)
                arrow.lineTo(x, y + 5 * d); arrow.lineTo(x - 10 * d, y + 10 * d); arrow.close()
                c.drawPath(arrow, meRing); c.drawPath(arrow, mePaint)
                c.restore()
            } else {
                c.drawCircle(x, y, 8 * d, meRing); c.drawCircle(x, y, 6.5f * d, mePaint)
            }
        }
    }
}
