package ru.bettercompanion.wear.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class HeadingCalibratorTest {
    /** Идём курсом [course] секунд [secs]; компас показывает course − [watchTurn] (часы повёрнуты влево). */
    private fun walk(c: HeadingCalibrator, course: Float, watchTurn: Float, secs: Int, start: Long = 0, looking: Boolean = true, speed: Float = 1.3f) {
        for (s in 0 until secs) {
            val t = start + s * 1000L
            for (k in 0 until 5) c.onCompass((course - watchTurn + 360f) % 360f, t + k * 200L)
            c.onCourse(course, speed, 10f, looking, t + 900)
        }
    }

    @Test fun learnsWristAngle() {
        val c = HeadingCalibrator()
        walk(c, 90f, 40f, 15)
        assertEquals(40f, c.offset, 0.5f)
        assertEquals(90f, c.apply(50f), 0.5f)
    }

    @Test fun wrapsAroundNorth() {
        val c = HeadingCalibrator()
        walk(c, 10f, 40f, 15) // компас 330°
        assertEquals(40f, c.offset, 0.5f)
        assertEquals(10f, c.apply(330f), 0.5f)
    }

    @Test fun ignoresWhenNotLooking() {
        val c = HeadingCalibrator()
        walk(c, 90f, 40f, 15, looking = false)
        assertEquals(0, c.samples)
    }

    @Test fun ignoresWhenStanding() {
        val c = HeadingCalibrator()
        walk(c, 90f, 40f, 15, speed = 0.3f)
        assertEquals(0, c.samples)
    }

    @Test fun needsStraightWalk() {
        val c = HeadingCalibrator()
        walk(c, 90f, 40f, 2)
        walk(c, 180f, 40f, 2, start = 2000) // повернул — окно с разбросом курса
        assertEquals(0, c.samples)
    }

    @Test fun rejectsAbsurdDelta() {
        val c = HeadingCalibrator()
        walk(c, 90f, 150f, 15)
        assertFalse(c.samples > 0)
    }

    @Test fun adaptsSlowlyAfterLearning() {
        val c = HeadingCalibrator()
        walk(c, 90f, 40f, 30)
        walk(c, 90f, 20f, 3, start = 40_000) // один короткий взгляд в другой позе
        assert(c.offset > 33f) { "offset=${c.offset}" }
    }
}
