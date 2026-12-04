package ru.bettercompanion.hybrid

import org.junit.Assert.assertEquals
import org.junit.Test

class ModePolicyTest {
    private fun s(choice: Choice = Choice.AUTO, nav: Boolean = false, online: Boolean = true, missing: Float = 0f,
                  phone: Boolean = true, blocked: Boolean = false) = Situation(choice, nav, online, missing, phone, blocked)

    @Test fun onlineUsesTiles() = assertEquals(Mode.TILES, ModePolicy().decide(s(), 0).mode)

    @Test fun offlineWithoutCacheUsesPhone() =
        assertEquals(Mode.PHONE, ModePolicy().decide(s(online = false, missing = 0.8f), 0).mode)

    @Test fun offlineButCachedStaysOnTiles() =
        assertEquals(Mode.TILES, ModePolicy().decide(s(online = false, missing = 0f), 0).mode)

    @Test fun navigationNeverStartsEngine() =
        assertEquals(Mode.TILES, ModePolicy().decide(s(nav = true, online = false, missing = 1f), 0).mode)

    @Test fun yieldedEngineFallsBackToTiles() =
        assertEquals(Mode.TILES, ModePolicy().decide(s(online = false, missing = 1f, blocked = true), 0).mode)

    @Test fun manualChoiceWins() {
        assertEquals(Mode.PHONE, ModePolicy().decide(s(choice = Choice.PHONE), 0).mode)
        assertEquals(Mode.TILES, ModePolicy().decide(s(choice = Choice.TILES, online = false, missing = 1f), 0).mode)
    }

    @Test fun hysteresis() {
        val p = ModePolicy()
        assertEquals(Mode.PHONE, p.decide(s(online = false, missing = 1f), 0).mode)
        assertEquals(Mode.PHONE, p.decide(s(online = true), 2_000).mode)   // сеть «мигнула» — не дёргаемся
        assertEquals(Mode.TILES, p.decide(s(online = true), 6_000).mode)
    }
}
