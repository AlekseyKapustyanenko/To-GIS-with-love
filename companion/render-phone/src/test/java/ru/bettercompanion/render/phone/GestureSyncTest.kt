package ru.bettercompanion.render.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Последовательности сняты с эмулятора (лог BC_Frames, 2026-12-03), время в мс. */
class GestureSyncTest {
    private val ms = 1_000_000L
    private fun GestureSync.f(ts: Long, prev: Long, diff: Int) = frame(ts * ms, prev * ms, diff)

    @Test fun slowEngine_frameStartedBeforeCallDoesNotContainGesture() {
        val s = GestureSync()
        s.f(13350000, 13349700, 3)
        s.done(12, 13350238 * ms)
        assertEquals(0, s.f(13350252, 13350000, 4))     // рисовался до вызова — без жеста
        assertEquals(12, s.f(13350600, 13350252, 135))  // начат после — с жестом
        s.done(13, 13351615 * ms)
        assertEquals(12, s.f(13352132, 13351471, 8))    // поставлен через 0,5 с после вызова, но начат до него
        assertEquals(13, s.f(13352615, 13352132, 172))
        s.done(14, 13352902 * ms)
        assertEquals(13, s.f(13353136, 13352615, 38))
        assertEquals(14, s.f(13353829, 13353136, 167))
    }

    @Test fun fastEngine_onDemandFrameRightAfterCallContainsGesture() {
        val s = GestureSync()
        s.f(14008645, 14008604, 72)
        s.done(2, 14008779 * ms)
        assertEquals(2, s.f(14008820, 14008645, 245))   // резкое изменение через 41 мс — жест уже в кадре
        assertEquals(2, s.f(14008858, 14008820, 50))    // дальше только пульсация
        assertEquals(2, s.f(14009126, 14009090, 52))    // кадр до вызова
        s.done(3, 14009170 * ms)
        assertEquals(3, s.f(14009233, 14009126, 252))
    }

    @Test fun pulseAloneNeverConfirmsEarly() {
        val s = GestureSync()
        s.done(5, 1000 * ms)
        assertEquals(0, s.f(1010, 990, 70))  // пульсация (≤70) сразу после вызова
        assertEquals(5, s.f(1050, 1010, 60)) // следующий кадр начат после вызова
    }

    @Test fun burstOfGestures() {
        val s = GestureSync()
        s.done(1, 100 * ms); s.done(2, 140 * ms); s.done(3, 180 * ms)
        assertEquals(2, s.f(200, 150, 10))
        assertEquals(3, s.f(260, 200, 10))
    }

    @Test fun noFramesAfterNoOpGesture_tickConfirms() {
        val s = GestureSync()
        s.f(0, -40, 0)
        s.done(7, 100 * ms)
        assertNull(s.tick(400 * ms))
        assertNull(s.tick(900 * ms))        // движок мог ещё рисовать
        assertEquals(7, s.tick(1400 * ms))
    }

    @Test fun watchRestartedCounting() {
        val s = GestureSync()
        s.done(30, 0); s.f(100, 50, 200)
        assertEquals(30, s.confirmed)
        s.done(1, 200 * ms)              // новая сессия на часах
        assertEquals(0, s.f(210, 190, 5))
        assertEquals(1, s.f(260, 210, 5))
    }

    @Test fun slowEngine_bigChangeOfPreviousGestureDoesNotConfirmNext() {
        // z5.log: щелчки безеля каждые ~0,4 с, движок рисует кадр 0,2–0,5 с
        val s = GestureSync()
        s.f(14224845, 14224653, 3)
        s.done(13, 14224945 * ms)
        assertEquals(0, s.f(14225073, 14224845, 4))
        s.done(14, 14225331 * ms)
        assertEquals(13, s.f(14225519, 14225073, 231))  // видно 13-й; 14-й пришёл, когда кадр уже рисовался
        s.done(15, 14225795 * ms)
        assertEquals(14, s.f(14226048, 14225519, 191))
        s.done(16, 14226182 * ms)
        assertEquals(15, s.f(14226460, 14226048, 186))
        assertEquals(16, s.f(14226838, 14226460, 165))
    }

    @Test fun tickWaitsForSlowFrame() {
        // z7.log: жест 34 подтвердился по таймеру, пока движок ещё рисовал кадр (0,4 с)
        val s = GestureSync()
        s.f(14597399, 14596896, 230)
        s.done(34, 14597498 * ms)
        assertNull(s.tick(14598150 * ms))
    }

    @Test fun zoomLimitDetected() {
        val s = GestureSync()
        s.f(1000, 960, 40)
        s.done(1, 1010 * ms, +1)
        s.f(1050, 1000, 60); s.f(1090, 1050, 200)          // приближение сработало
        assertEquals(0, s.limits)
        s.done(2, 1100 * ms, +1)
        s.f(1130, 1090, 50); s.f(1170, 1130, 55)           // кадр почти не изменился — предел
        assertEquals(GestureSync.LIMIT_MAX, s.limits)
        s.done(3, 1200 * ms, -1)
        s.f(1230, 1170, 40); s.f(1270, 1230, 210)          // отдалили — предел снят
        assertEquals(0, s.limits)
    }

    @Test fun zoomEffectSeenOneFrameBeforeConfirmation() {
        // zl2.log: изменение 141 (ниже порога «резкого») пришло кадром раньше, подтверждающий кадр тихий
        val s = GestureSync()
        s.f(15120427, 15120369, 13)
        s.done(8, 15120731 * ms, +1)
        assertEquals(0, s.f(15120823, 15120427, 141))
        assertEquals(8, s.f(15121117, 15121022, 22))
        assertEquals(0, s.limits)
    }

    @Test fun tickDoesNotSetLimit() {
        val s = GestureSync()
        s.f(0, -40, 10)
        s.done(1, 100 * ms, +1)
        assertEquals(1, s.tick(2000 * ms))
        assertEquals(0, s.limits)
    }
}
