package ru.bettercompanion.wear.nav

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GazeDetectorTest {
    private val G = 9.81f
    private fun tilt(d: GazeDetector, deg: Double, t: Long) =
        d.update(0f, (G * Math.sin(Math.toRadians(deg))).toFloat(), (G * Math.cos(Math.toRadians(deg))).toFloat(), t)

    @Test fun armDownTurnsOffAfterDelay() {
        val d = GazeDetector()
        tilt(d, 90.0, 0)         // рука опущена: экран вертикально
        assertTrue(d.looking)
        tilt(d, 90.0, 1000)
        assertTrue(d.looking)
        assertTrue(tilt(d, 90.0, 1300))
        assertFalse(d.looking)
    }

    @Test fun briefSwingDoesNotTurnOff() {
        val d = GazeDetector()
        tilt(d, 85.0, 0); tilt(d, 85.0, 800)
        tilt(d, 40.0, 900)       // снова смотрю
        tilt(d, 85.0, 1000); tilt(d, 85.0, 2000)
        assertTrue(d.looking)
    }

    @Test fun raisingTurnsOnImmediately() {
        val d = GazeDetector()
        tilt(d, 90.0, 0); tilt(d, 90.0, 2000)
        assertFalse(d.looking)
        tilt(d, 45.0, 2100)
        assertTrue(d.looking)
    }

    @Test fun hysteresisBandKeepsState() {
        val d = GazeDetector()
        tilt(d, 90.0, 0); tilt(d, 90.0, 2000)
        tilt(d, 65.0, 2100)      // между порогами — не включаем
        assertFalse(d.looking)
    }

    @Test fun faceDownIsNotLooking() {
        val d = GazeDetector()
        d.update(0f, 0f, -G, 0); d.update(0f, 0f, -G, 1500)
        assertFalse(d.looking)
    }
}
