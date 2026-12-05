package ru.bettercompanion.wear.map

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.GestureDetector
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import androidx.core.view.ViewConfigurationCompat
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Тайловая карта для часов.
 *  - pan пальцем (+ инерция), pinch, двойной тап = приблизить;
 *  - колёсико/безель (rotary) = зум;
 *  - режим «следовать за мной», поворот карты по курсу (опционально);
 *  - оверлеи: линия маршрута, пройденный трек, своя позиция.
 *
 * Координаты камеры — нормализованные координаты мира (double), экранные считаются
 * относительно центра камеры, поэтому точность float не теряется на больших зумах.
 */
class MapView(context: Context) : View(context) {

    // ---------- камера ----------
    private var cx = Mercator.x(37.6208)   // Москва по умолчанию
    private var cy = Mercator.y(55.7539)
    private var zoom = 15.0
    private var targetZoom = 15.0
    /** Поворот карты, градусы (по часовой). 0 = север вверху. */
    private var rotationDeg = 0.0
    private var targetRotationDeg = 0.0

    /** Размер тайла на экране, px, на целом уровне зума. */
    private val tilePx: Double = 256.0 * resources.displayMetrics.density

    var minZoom = 3.0
    var maxZoom = 19.5
    private val maxDataZoom = 18

    // ---------- состояние «где я» ----------
    private var me: WorldPoint? = null
    private var meBearing: Float? = null
    private var meAccuracyM = 0f
    /** Куда смотрят часы (компас), градусы от севера; null — датчика нет. */
    private var heading: Float? = null

    var follow = true
        set(value) {
            field = value
            if (value) me?.let { animateCenterTo(it) }
            updateTargetRotation()
            onFollowChanged?.invoke(value)
            invalidate()
        }
    var courseUp = false
        set(value) { field = value; updateTargetRotation(); invalidate() }
    var onFollowChanged: ((Boolean) -> Unit)? = null
    /** Камера наружу — чтобы переключать режимы (тайлы ↔ карта с телефона) на том же месте. */
    val centerLat: Double get() = Mercator.lat(cy)
    val centerLon: Double get() = Mercator.lon(cx)
    val zoomLevel: Double get() = zoom
    fun setCamera(lat: Double, lon: Double, z: Double) {
        cx = Mercator.x(lon); cy = Mercator.y(lat); zoom = z.coerceIn(minZoom, maxZoom); targetZoom = zoom
        follow = false; invalidate()
    }
    /** Доля видимых тайлов, которых нет ни в памяти, ни в запасных уровнях (последний кадр). */
    @Volatile var missingRatio = 0f; private set
    var onLongPress: (() -> Unit)? = null
    /** Двойной тап; не задан — приблизить. */
    var onDoubleTap: (() -> Unit)? = null

    // ---------- оверлеи ----------
    private var route: List<WorldPoint> = emptyList()

    // ---------- плавное перемещение центра ----------
    private var animFromX = 0.0; private var animFromY = 0.0
    private var animToX = 0.0; private var animToY = 0.0
    private var animStart = 0L
    private var animating = false

    // ---------- рисование ----------
    private val tilePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val src = Rect()
    private val dst = RectF()
    private val bgColor = Color.rgb(0xEC, 0xE8, 0xE0)
    private val routePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        color = Color.rgb(0x1B, 0xA1, 0x36); strokeWidth = 7f * resources.displayMetrics.density
    }
    private val routeCasing = Paint(routePaint).apply {
        color = Color.WHITE; strokeWidth = routePaint.strokeWidth + 3f * resources.displayMetrics.density
    }
    private val mePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x1E, 0x6F, 0xF0) }
    private val meRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val accuracyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(40, 0x1E, 0x6F, 0xF0) }
    private val path = Path()
    private val arrow = Path()

    private val tileListener: () -> Unit = { postInvalidateOnAnimation() }

    // ---------- жесты ----------
    private val scroller = OverScroller(context)
    private var lastFlingX = 0
    private var lastFlingY = 0

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            scroller.forceFinished(true); return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            panByScreen(dx.toDouble(), dy.toDouble()); return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            lastFlingX = 0; lastFlingY = 0
            scroller.fling(0, 0, -vx.toInt(), -vy.toInt(),
                Int.MIN_VALUE, Int.MAX_VALUE, Int.MIN_VALUE, Int.MAX_VALUE)
            postInvalidateOnAnimation(); return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            onDoubleTap?.invoke() ?: zoomBy(1.0); return true
        }

        override fun onLongPress(e: MotionEvent) {
            onLongPress?.invoke()
        }
    })

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val dz = ln(d.scaleFactor.toDouble()) / ln(2.0)
            zoom = (zoom + dz).coerceIn(minZoom, maxZoom); targetZoom = zoom
            invalidate(); return true
        }
    })

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    // =================================================================== API

    fun setMyLocation(lat: Double, lon: Double, bearing: Float?, accuracyM: Float) {
        val p = WorldPoint.of(lat, lon)
        me = p
        meBearing = bearing
        meAccuracyM = accuracyM
        if (follow) animateCenterTo(p)
        updateTargetRotation()
        invalidate()
    }

    /** Компас: стрелка «куда смотрю» показывается и стоя на месте. */
    fun setHeading(deg: Float?) {
        val old = heading
        heading = deg
        if (courseUp) { updateTargetRotation(); if (abs(normDeg(targetRotationDeg - rotationDeg)) > 0.3) postInvalidateOnAnimation() }
        if (me != null && (old == null || deg == null || abs(normDeg((deg - old).toDouble())) > 1.5)) invalidate()
    }

    fun setRoute(points: List<WorldPoint>) {
        route = points; invalidate()
    }

    fun zoomBy(dz: Double) {
        targetZoom = (targetZoom + dz).coerceIn(minZoom, maxZoom)
        postInvalidateOnAnimation()
    }

    // =================================================================== ввод

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestures.onTouchEvent(event)
        return true
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_SCROLL &&
            event.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
            val v = event.getAxisValue(MotionEvent.AXIS_SCROLL) *
                ViewConfigurationCompat.getScaledVerticalScrollFactor(ViewConfiguration.get(context), context)
            // По часовой (AXIS_SCROLL < 0) = приблизить. Безель Galaxy Watch: щелчок ≈ полуровня.
            zoomBy((-v / (128f * resources.displayMetrics.density)).toDouble().coerceIn(-1.0, 1.0))
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        MapKit.tiles.addListener(tileListener)
        requestFocus()
    }

    override fun onDetachedFromWindow() {
        MapKit.tiles.removeListener(tileListener)
        super.onDetachedFromWindow()
    }

    private fun panByScreen(dx: Double, dy: Double) {
        // экранный сдвиг → сдвиг в мире с учётом поворота
        val a = Math.toRadians(rotationDeg)
        val wx = dx * cos(a) + dy * sin(a)
        val wy = -dx * sin(a) + dy * cos(a)
        val worldPx = tilePx * 2.0.pow(zoom)
        cx = wrap(cx + wx / worldPx)
        cy = (cy + wy / worldPx).coerceIn(0.0, 1.0)
        animating = false
        if (follow) follow = false
        invalidate()
    }

    private fun animateCenterTo(p: WorldPoint) {
        animFromX = cx; animFromY = cy
        // кратчайший путь через антимеридиан
        var tx = p.x
        if (tx - cx > 0.5) tx -= 1.0 else if (cx - tx > 0.5) tx += 1.0
        animToX = tx; animToY = p.y
        animStart = System.nanoTime()
        animating = true
        postInvalidateOnAnimation()
    }

    private fun updateTargetRotation() {
        targetRotationDeg = if (courseUp) {
            // Компас (куда смотрю) — работает и стоя; без него — курс GPS. Сдвиг карты пальцем режим не меняет:
            // карта продолжает вращаться вокруг центра экрана.
            (heading ?: meBearing)?.let { -it.toDouble() } ?: targetRotationDeg
        } else 0.0
    }

    // =================================================================== анимации

    private fun stepAnimations(): Boolean {
        var more = false
        if (scroller.computeScrollOffset()) {
            val x = scroller.currX; val y = scroller.currY
            panByScreen((x - lastFlingX).toDouble(), (y - lastFlingY).toDouble())
            lastFlingX = x; lastFlingY = y
            more = true
        }
        if (abs(targetZoom - zoom) > 0.002) {
            zoom += (targetZoom - zoom) * 0.25; more = true
        } else zoom = targetZoom
        val dr = normDeg(targetRotationDeg - rotationDeg)
        if (abs(dr) > 0.3) { rotationDeg = normDeg(rotationDeg + dr * 0.2); more = true } else rotationDeg = targetRotationDeg
        if (animating) {
            val t = ((System.nanoTime() - animStart) / 600e6).coerceIn(0.0, 1.0)
            val e = 1 - (1 - t) * (1 - t)
            cx = wrap(animFromX + (animToX - animFromX) * e)
            cy = animFromY + (animToY - animFromY) * e
            if (t >= 1.0) animating = false else more = true
        }
        return more
    }

    // =================================================================== рисование

    override fun onDraw(canvas: Canvas) {
        val more = stepAnimations()
        canvas.drawColor(bgColor)
        val w = width.toDouble(); val h = height.toDouble()
        val hx = w / 2; val hy = h / 2

        canvas.save()
        canvas.rotate(rotationDeg.toFloat(), hx.toFloat(), hy.toFloat())
        drawTiles(canvas, w, h, hx, hy)
        drawOverlays(canvas, hx, hy)
        canvas.restore()

        if (more) postInvalidateOnAnimation()
    }

    private fun drawTiles(canvas: Canvas, w: Double, h: Double, hx: Double, hy: Double) {
        val tiles = MapKit.tiles
        val zi = floor(zoom + 0.5).toInt().coerceIn(0, maxDataZoom)
        val n = 1 shl zi
        val ts = tilePx * 2.0.pow(zoom - zi)       // размер тайла на экране
        val ctx = cx * n; val cty = cy * n          // центр в тайлах
        val r = hypot(w, h) / 2 / ts + 1
        val x0 = floor(ctx - r).toInt(); val x1 = floor(ctx + r).toInt()
        val y0 = floor(cty - r).toInt().coerceAtLeast(0); val y1 = floor(cty + r).toInt().coerceAtMost(n - 1)

        val missing = ArrayList<IntArray>()
        var total = 0; var blank = 0
        for (ty in y0..y1) for (tx in x0..x1) {
            total++
            val left = hx + (tx - ctx) * ts
            val top = hy + (ty - cty) * ts
            dst.set(left.toFloat(), top.toFloat(), (left + ts).toFloat() + 0.5f, (top + ts).toFloat() + 0.5f)
            val wx = Math.floorMod(tx, n)
            val bmp = tiles.peek(zi, wx, ty)
            if (bmp != null) {
                canvas.drawBitmap(bmp, null, dst, tilePaint)
            } else {
                missing += intArrayOf(wx, ty, ((tx - ctx) * (tx - ctx) + (ty - cty) * (ty - cty) * 1.0).roundToInt())
                if (!drawFallback(canvas, zi, wx, ty)) blank++
            }
        }
        missingRatio = if (total == 0) 0f else blank.toFloat() / total
        // дальние раньше → LIFO-очередь загрузит центр первым
        missing.sortByDescending { it[2] }
        for (m in missing) tiles.request(zi, m[0], m[1])
    }

    /** Нет тайла — рисуем увеличенный кусок родительского. */
    private fun drawFallback(canvas: Canvas, zi: Int, x: Int, y: Int): Boolean {
        val tiles = MapKit.tiles
        for (d in 1..5) {
            val pz = zi - d
            if (pz < 0) return false
            val parent = tiles.peek(pz, x shr d, y shr d) ?: continue
            val sub = parent.width shr d
            if (sub <= 0) return false
            val sx = (x - ((x shr d) shl d)) * sub
            val sy = (y - ((y shr d) shl d)) * sub
            src.set(sx, sy, sx + sub, sy + sub)
            canvas.drawBitmap(parent, src, dst, tilePaint)
            return true
        }
        return false
    }

    private fun drawOverlays(canvas: Canvas, hx: Double, hy: Double) {
        val worldPx = tilePx * 2.0.pow(zoom)
        fun sx(p: WorldPoint): Float {
            var dx = p.x - cx
            if (dx > 0.5) dx -= 1.0 else if (dx < -0.5) dx += 1.0
            return (hx + dx * worldPx).toFloat()
        }
        fun sy(p: WorldPoint) = (hy + (p.y - cy) * worldPx).toFloat()

        if (route.size > 1) {
            path.reset()
            route.forEachIndexed { i, p -> if (i == 0) path.moveTo(sx(p), sy(p)) else path.lineTo(sx(p), sy(p)) }
            canvas.drawPath(path, routeCasing)
            canvas.drawPath(path, routePaint)
        }
        val m = me ?: return
        val x = sx(m); val y = sy(m)
        val d = resources.displayMetrics.density
        val accPx = (meAccuracyM / metersPerPixel(m)).toFloat()
        if (accPx > 12 * d) canvas.drawCircle(x, y, accPx, accuracyPaint)
        // Компас важнее курса GPS: показывает, куда смотришь, даже стоя; курс — если компаса нет
        val b = heading ?: meBearing
        if (b != null) {
            canvas.save()
            canvas.rotate(b, x, y)
            arrow.reset()
            arrow.moveTo(x, y - 16 * d); arrow.lineTo(x + 10 * d, y + 10 * d)
            arrow.lineTo(x, y + 5 * d); arrow.lineTo(x - 10 * d, y + 10 * d); arrow.close()
            canvas.drawPath(arrow, meRing.apply { style = Paint.Style.STROKE; strokeWidth = 3 * d })
            canvas.drawPath(arrow, mePaint)
            meRing.style = Paint.Style.FILL
            canvas.restore()
        } else {
            canvas.drawCircle(x, y, 9 * d, meRing)
            canvas.drawCircle(x, y, 6.5f * d, mePaint)
        }
    }

    // =================================================================== утилиты

    private fun metersPerPixel(p: WorldPoint): Double {
        val lat = Math.toRadians(Mercator.lat(p.y))
        return 40_075_016.686 * cos(lat) / (tilePx * 2.0.pow(zoom))
    }

    private fun distPx(a: WorldPoint, b: WorldPoint, z: Double): Double =
        hypot(a.x - b.x, a.y - b.y) * tilePx * 2.0.pow(z)

    private fun wrap(x: Double): Double = x - floor(x)
    private fun normDeg(a: Double): Double { var r = a % 360; if (r > 180) r -= 360; if (r < -180) r += 360; return r }
}
