package it.minimapnav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

/** Le strade che corrono accanto al percorso: rampe, complanari, aree di servizio. */
class RouteFollowerTest {
    /** Un punto a [m] metri verso nord e [side] metri a destra. */
    private fun at(m: Double, side: Double) =
        Geo.move(45.0, 9.0, 0.0, m).let { Geo.move(it.first, it.second, PI / 2, side) }.let { LL(it.first, it.second) }

    private fun line(side: Double) = (0..50).map { at(it * 100.0, side) }

    private fun route(motorway: Boolean) =
        Route(1, line(0.0), listOf(Crossing(0.0, 0, 1, motorway, false, false, if (motorway) 160.0 else 400.0)), emptyList())

    private val beside = listOf(Road(line(0.0), 1), Road(line(24.0), 1))

    /** Dopo quanti secondi a [side] metri dalla linea il percorso risulta lasciato, o null se non succede in un minuto. */
    private fun leftAfter(side: Double, roads: List<Road>, motorway: Boolean = true, accuracyM: Double = 5.0): Int? {
        val f = RouteFollower(route(motorway)) { p, heading -> RouteFollower.nearest(roads, p, heading) }
        for (s in 0..9) f.update(Fix(at(s * 30.0, 0.0), 0.0, 30.0, accuracyM, s * 1000L))
        for (s in 10..70) {
            f.update(Fix(at(s * 30.0, side), 0.0, 30.0, accuracyM, s * 1000L))
            if (f.off) return s - 10
        }
        return null
    }

    @Test
    fun aRoadBesideTheMotorwayIsNoticedOnlyThanksToTheMap() {
        assertNull(leftAfter(24.0, emptyList()))
        assertEquals(3, leftAfter(24.0, beside))
    }

    @Test
    fun aWrongPositionIsNotAnotherRoad() {
        // Spostata di lato, ma lì non passa nessuna strada, o ci passa solo quella nel verso opposto.
        assertNull(leftAfter(24.0, beside.take(1)))
        assertNull(leftAfter(24.0, listOf(beside[0], Road(line(24.0), -1))))
        // A metà tra le due, o con un GPS che dice di non essere preciso, non si decide.
        assertNull(leftAfter(14.0, beside))
        assertNull(leftAfter(24.0, beside, accuracyM = 12.0))
        // In città i palazzi spostano la posizione di più: lì vale solo la distanza.
        assertNull(leftAfter(24.0, beside, motorway = false))
    }

    @Test
    fun aShortBounceTowardsTheOtherRoadDoesNotCount() {
        val f = RouteFollower(route(true)) { p, heading -> RouteFollower.nearest(beside, p, heading) }
        for (s in 0..60) {
            f.update(Fix(at(s * 30.0, if (s % 10 in 5..7) 24.0 else 2.0), 0.0, 30.0, 5.0, s * 1000L))
            assertFalse("dopo $s secondi", f.off)
        }
    }

    @Test
    fun theNearestRoadGoesTheRightWay() {
        assertEquals(4.0, RouteFollower.nearest(beside, at(1000.0, 20.0), 0.0)!!, 0.1)
        assertEquals(20.0, RouteFollower.nearest(listOf(beside[0], Road(line(24.0), -1)), at(1000.0, 20.0), 0.0)!!, 0.1)
        assertTrue(RouteFollower.nearest(beside, at(1000.0, 20.0), PI) == null)
    }
}
