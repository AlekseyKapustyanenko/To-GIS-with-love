package ru.bettercompanion.wear.nav

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import kotlin.math.sqrt

/**
 * «Смотрю на часы»: циферблат обращён вверх, как при взгляде на время.
 * По вектору гравитации: доля g вдоль оси Z экрана. Рука опущена — Z≈0, поднята к лицу — Z заметно > 0.
 * Включается сразу, выключается только после [EXIT_MS] подряд «не смотрю» — чтобы взмах рукой на ходу
 * не гасил экран.
 */
class GazeDetector {
    var looking = true; private set // экран только что включился — скорее всего, на него смотрят
    private var awaySince = -1L

    /** @return true, если [looking] изменился. */
    fun update(x: Float, y: Float, z: Float, nowMs: Long): Boolean {
        val n = sqrt(x * x + y * y + z * z)
        if (n < 1f) return false // невесомость/мусор
        val up = z / n
        val was = looking
        if (up >= ENTER) { looking = true; awaySince = -1 }
        else if (up < EXIT) {
            if (awaySince < 0) awaySince = nowMs
            if (looking && nowMs - awaySince >= EXIT_MS) looking = false
        } else awaySince = -1 // между порогами — гистерезис, состояние не меняем
        return looking != was
    }

    fun reset() { looking = true; awaySince = -1 }

    companion object {
        const val ENTER = 0.5f  // экран отклонён от горизонтали меньше ~60°
        const val EXIT = 0.3f   // больше ~72°
        const val EXIT_MS = 1200L
    }
}

/** Слушает гравитацию (или сглаженный акселерометр) и сообщает о смене «смотрю/не смотрю». */
class WristGaze(private val sensors: SensorManager, private val onChange: (Boolean) -> Unit) {
    private val detector = GazeDetector()
    private var running = false
    val looking get() = detector.looking

    private val listener = object : SensorEventListener {
        private val g = FloatArray(3); private var primed = false
        override fun onSensorChanged(e: SensorEvent) {
            if (e.sensor.type == Sensor.TYPE_ACCELEROMETER) {
                if (!primed) { e.values.copyInto(g, 0, 0, 3); primed = true }
                else for (i in 0..2) g[i] += (e.values[i] - g[i]) * 0.15f // НЧ-фильтр: шаги не нужны
            } else e.values.copyInto(g, 0, 0, 3)
            if (detector.update(g[0], g[1], g[2], SystemClock.elapsedRealtime())) onChange(detector.looking)
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    /** @return false, если датчиков нет (тогда [looking] всегда true). */
    fun start(): Boolean {
        if (running) return true
        val s = sensors.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return false
        detector.reset()
        running = sensors.registerListener(listener, s, SensorManager.SENSOR_DELAY_NORMAL)
        return running
    }

    fun stop() {
        if (!running) return
        sensors.unregisterListener(listener)
        running = false
        detector.reset()
    }
}
