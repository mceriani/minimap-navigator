package it.minimapnav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs

/** Il pezzo di percorso vero che si disegna attorno all'auto. */
class LiveTripTest {
    private val real = Route.parse(javaClass.getResource("/percorso-vero.json")!!.readText(), 7)!!
    private fun p(x: Double, y: Double) = Geo.move(45.5, 9.2, PI / 2, x).let { Geo.move(it.first, it.second, 0.0, y) }.let { LL(it.first, it.second) }
    private fun route(points: List<LL>) = Route(1, points, listOf(Crossing(0.0, 0, 1, false, false, false, 60.0)), emptyList())

    @Test
    fun theLineFollowsARealRouteFromStartToEnd() {
        var m = 0.0
        var t = LiveTrip(real, m, emptyList(), emptyList(), emptyList())
        var last: LL? = null
        while (m < real.length) {
            if (!t.goodFor(real, m)) t = LiveTrip(real, m, emptyList(), emptyList(), emptyList())
            val at = t.line.at(t.lineM(m))
            assertTrue("a $m m", Geo.distance(at, real.at(m).first) < 7)
            // Rifacendo il pezzo la linea non deve spostarsi sotto l'auto.
            last?.let { assertTrue("salto a $m m", Geo.distance(at, it) < 11) }
            last = at
            assertTrue(t.lineM(m) <= t.tripM)
            m += 7
        }
        assertEquals(real.points.last(), t.end)
        assertEquals(t.tripM, t.lineM(real.length), 0.5)
    }

    @Test
    fun aRoundaboutIsDrawnRoundAndTheCarStaysOnIt() {
        // Un anello di 20 m di raggio disegnato con otto lati, da sud a nord, girando a destra dell'isola.
        val ring = (0..8).map { p(20 * Math.sin(-it * PI / 4), -20 * Math.cos(it * PI / 4)) }.reversed()
        val rings = listOf(Ring(ring, emptyList()))
        val r = route(listOf(p(0.0, -300.0)) + ring.take(5) + p(0.0, 300.0))
        val t = LiveTrip(r, 200.0, rings, emptyList(), listOf(100.0, 500.0))
        val center = p(0.0, 0.0)
        for (m in 285..335) assertEquals("a $m m", 20.0, Geo.distance(t.line.at(t.lineM(m.toDouble())), center), 2.5)
        assertTrue(t.tripM > r.length)
        assertEquals("il semaforo prima dell'anello non si sposta", 100.0, t.lights[0], 1.0)
        assertTrue(t.lights[1] > 500)
    }

    @Test
    fun roundaboutsAreLookedForOnlyWhenTheTilesChange() {
        val loop = (0..12).map { p(20 * Math.cos(it * PI / 6), 20 * Math.sin(it * PI / 6)) }
        fun tile(vararg roads: Road) = RoadTile(roads.toList(), emptyList(), emptyList())
        val a = tile(Road(loop, 1))
        val b = tile(Road(listOf(p(20.0, 0.0), p(200.0, 0.0))))
        val around = RingsAround()
        val first = around.of(listOf(a, b))
        assertEquals(1, first.size)
        assertSame("stessi riquadri, in un altro ordine", first, around.of(listOf(b, a)))
        assertEquals("un riquadro riscaricato", 0, around.of(listOf(tile(), b)).size)
        assertEquals(1, around.of(listOf(a, b)).size)
    }

    @Test
    fun turningBackOnTheSameRoadKeepsTheMetresInOrder() {
        val r = route(listOf(p(0.0, 0.0), p(0.0, 403.0), p(3.0, 403.0), p(3.0, 0.0)))
        val t = LiveTrip(r, 0.0, emptyList(), emptyList(), emptyList())
        for (m in 0..800 step 5) assertTrue("a $m m: ${t.lineM(m.toDouble())}", abs(t.lineM(m.toDouble()) - m) < 6)
    }

    @Test
    fun onlyAPieceOfALongRouteIsPrepared() {
        val long = route((0..600).map { p(0.0, it * 1000.0) })
        val t = LiveTrip(long, 300_000.0, emptyList(), emptyList(), listOf(1000.0, 301_000.0, 500_000.0))
        assertEquals(LiveTrip.BEHIND_M + LiveTrip.AHEAD_M, t.tripM, 5.0)
        assertNull(t.end)
        assertEquals(1, t.lights.size)
        assertEquals(LiveTrip.BEHIND_M + 1000, t.lights[0], 3.0)
        assertTrue(t.goodFor(long, 300_400.0))
        assertFalse(t.goodFor(long, 300_600.0))
        assertFalse(t.goodFor(route(long.points), 300_000.0))
        assertNotNull(LiveTrip(long, long.length, emptyList(), emptyList(), emptyList()).end)
    }
}
