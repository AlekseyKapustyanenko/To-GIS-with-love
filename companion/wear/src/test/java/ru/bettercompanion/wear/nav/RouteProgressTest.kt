package ru.bettercompanion.wear.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.bettercompanion.wear.map.WorldPoint

class RouteProgressTest {
    // Дубай Марина, шаг ~0.001° (~100 м)
    private fun p(lat: Double, lon: Double) = WorldPoint.of(lat, lon)
    private val line = listOf(p(25.0, 55.0), p(25.0, 55.001), p(25.0, 55.002), p(25.0, 55.003))

    @Test fun noLocationAllAhead() {
        val rp = RouteProgress().apply { setRoute(line) }
        assertEquals(0, rp.split(null, 5f).split)
    }

    @Test fun splitsAtProjection() {
        val rp = RouteProgress().apply { setRoute(line) }
        val s = rp.split(p(25.00005, 55.0015), 5f) // ~5 м в стороне, на середине 2-го отрезка
        assertEquals(2, s.split)
        assertEquals(line.size + 1, s.points.size)
        assertEquals(WorldPoint.of(25.0, 55.0015).x, s.points[2].x, 1e-9)
    }

    @Test fun doesNotJumpBackOnLoop() {
        // туда и обратно по той же улице
        val loop = line + line.reversed().drop(1)
        val rp = RouteProgress().apply { setRoute(loop) }
        rp.split(p(25.0, 55.0029), 5f)               // дошли почти до разворота
        val back = rp.split(p(25.0, 55.0005), 5f)     // идём обратно — это конец, не начало
        assertTrue(back.split > line.size)
    }

    @Test fun farAwayDoesNotCommitProgress() {
        val rp = RouteProgress().apply { setRoute(line) }
        rp.split(p(25.01, 55.003), 5f)                // ~1 км от линии, ближе к концу
        assertEquals(1, rp.split(p(25.0, 55.0001), 5f).split) // пришли к старту — отсчёт с начала
    }

    @Test fun newRouteResets() {
        val rp = RouteProgress().apply { setRoute(line) }
        rp.split(p(25.0, 55.0025), 5f)
        rp.setRoute(line)
        assertEquals(1, rp.split(p(25.0, 55.0005), 5f).split)
    }
}
