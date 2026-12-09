package ru.bettercompanion.wear.nav

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Поправка компаса под то, как человек держит руку. Часы, поднятые «посмотреть время», повёрнуты
 * относительно направления ходьбы на 30–60°, и стрелка смотрит на 10–11 часов. Пока человек идёт прямо
 * и смотрит на часы, разница «курс GPS − компас» и есть этот угол: копим её круговым средним.
 * Итоговое направление = компас + [offset]. Заодно гасит магнитное склонение и постоянную ошибку компаса.
 */
class HeadingCalibrator(offset: Float = 0f, samples: Int = 0) {
    /** Поправка, градусы, −180…180. */
    var offset = offset; private set
    var samples = samples; private set

    private var compass = Float.NaN
    private var compassAt = 0L
    private var turnRate = 0f // °/с, сглаженная
    private val courses = ArrayDeque<Pair<Long, Float>>()
    private var lastSampleAt = Long.MIN_VALUE / 2

    /** Сырое направление компаса (без поправки). */
    fun onCompass(deg: Float, nowMs: Long) {
        if (!compass.isNaN()) {
            val dt = (nowMs - compassAt) / 1000f
            if (dt > 0f) turnRate += (abs(wrap(deg - compass)) / dt - turnRate) * 0.2f
        }
        compass = deg; compassAt = nowMs
    }

    /**
     * Курс движения из GPS. @return true, если поправка изменилась.
     * @param looking часы подняты к глазам (только в этой позе угол имеет смысл)
     */
    fun onCourse(course: Float?, speed: Float?, courseAccuracy: Float?, looking: Boolean, nowMs: Long): Boolean {
        if (course == null || speed == null || speed < MIN_SPEED || (courseAccuracy != null && courseAccuracy > MAX_COURSE_ACC)) {
            courses.clear(); return false
        }
        courses.addLast(nowMs to course)
        while (courses.first().first < nowMs - WINDOW_MS) courses.removeFirst()

        if (!looking || compass.isNaN() || nowMs - compassAt > 500 || turnRate > MAX_TURN_RATE) return false
        if (nowMs - courses.first().first < WINDOW_MS - 1000 || courses.size < 3) return false // мало истории
        if (courses.any { abs(wrap(it.second - course)) > MAX_COURSE_SPREAD }) return false   // поворачивает
        if (nowMs - lastSampleAt < 1000) return false

        val delta = wrap(course - compass)
        if (abs(delta) > MAX_DELTA) return false
        lastSampleAt = nowMs
        // Круговое среднее с весом 1/(n+1): первые замеры быстро находят угол, дальше — медленное уточнение
        val w = maxOf(1f / (samples + 1), MIN_WEIGHT)
        val r = Math.toRadians(offset.toDouble()); val d = Math.toRadians(delta.toDouble())
        val s = (1 - w) * sin(r) + w * sin(d); val c = (1 - w) * cos(r) + w * cos(d)
        offset = Math.toDegrees(atan2(s, c)).toFloat()
        samples = minOf(samples + 1, MAX_SAMPLES)
        return true
    }

    fun apply(compassDeg: Float) = (compassDeg + offset + 720f) % 360f

    fun reset() { offset = 0f; samples = 0; lastSampleAt = Long.MIN_VALUE / 2 }

    companion object {
        const val MIN_SPEED = 0.8f        // м/с: стоя курса нет
        const val MAX_COURSE_ACC = 20f    // °
        const val WINDOW_MS = 4000L       // столько идём прямо
        const val MAX_COURSE_SPREAD = 15f // °
        const val MAX_TURN_RATE = 20f     // °/с: рука держится ровно
        const val MAX_DELTA = 100f        // больше — что-то не то (идёт боком, курс врёт)
        const val MIN_WEIGHT = 0.05f
        const val MAX_SAMPLES = 19        // вес не опускается ниже MIN_WEIGHT — поправка подстраивается под новую привычку

        fun wrap(d: Float): Float { var x = d % 360f; if (x > 180f) x -= 360f; if (x < -180f) x += 360f; return x }
    }
}
