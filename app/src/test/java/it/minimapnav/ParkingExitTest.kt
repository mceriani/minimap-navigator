package it.minimapnav

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Chi parte da un parcheggio, lontano dalla linea. Se esce da un'altra parte serve un percorso nuovo; se sta solo cercando l'uscita tra le corsie
 * no, altrimenti il percorso cambierebbe di continuo.
 */
class ParkingExitTest {
    private val real = Route.parse(javaClass.getResource("/percorso-vero.json")!!.readText(), 1)!!

    /** Una strada dritta verso nord di 3 km, con un bivio ogni 100 metri. Il parcheggio è a est, le coordinate sono in metri. */
    private val straight = (0..30).map { at(0.0, it * 100.0) }.let { p ->
        Route(1, p, (0..29).map { Crossing(it * 100.0, it, 2, false, false, false, 10.0) }, listOf(Maneuver(Turn.ARRIVE, 3000.0, p.last())))
    }

    private fun at(east: Double, north: Double) = LL(45.0 + north / 111_195, 9.0 + east / (111_195 * cos(Math.toRadians(45.0))))

    /** Dopo quanti secondi se ne accorge, andando da un punto all'altro a [v] metri al secondo. Null se arriva in fondo senza ricalcolare. */
    private fun RouteFollower.drive(v: Double, vararg points: Pair<Double, Double>): Int? {
        var s = 0
        for (k in 0..5) update(Fix(at(points[0].first, points[0].second), null, 0.0, 5.0, k * 1000L))
        for ((a, b) in points.toList().zipWithNext()) {
            val length = hypot(b.first - a.first, b.second - a.second)
            val heading = atan2(b.first - a.first, b.second - a.second)
            var m = v
            while (m < length) {
                s++
                update(Fix(at(a.first + (b.first - a.first) * m / length, a.second + (b.second - a.second) * m / length), heading, v, 5.0, (5 + s) * 1000L))
                if (off) return s
                m += v
            }
        }
        return null
    }

    /** Su un percorso vero: l'auto parte a [aside] metri dall'inizio e se ne va dritta a 36 all'ora, in dodici direzioni. */
    private fun never(aside: Double) = (0 until 360 step 30).filter { degrees ->
        val f = RouteFollower(real)
        val a = real.points[0]
        val h = Math.toRadians(degrees.toDouble())
        fun p(m: Double) = LL(a.lat + m * cos(h) / 111_195, a.lon + m * sin(h) / (111_195 * cos(Math.toRadians(a.lat))))
        for (s in 0..10) f.update(Fix(p(aside), null, 0.0, 5.0, s * 1000L))
        (1..40).none { s ->
            f.update(Fix(p(aside + s * 10), h, 10.0, 5.0, (10 + s) * 1000L))
            f.off
        }
    }

    @Test fun uscita_da_un_altra_parte_ricalcola_in_ogni_direzione() {
        assertEquals("dalla strada", emptyList<Int>(), never(0.0))
        assertEquals("da un parcheggio", emptyList<Int>(), never(70.0))
    }

    @Test fun chi_cerca_l_uscita_tra_le_corsie_non_ha_ricalcoli() {
        // Quattro corsie da 120 metri avanti e indietro, prima verso il fondo e poi verso la strada.
        val lanes = arrayOf(60.0 to 20.0, 60.0 to 140.0, 100.0 to 140.0, 100.0 to 20.0, 140.0 to 20.0, 140.0 to 140.0, 60.0 to 140.0, 60.0 to 10.0, 0.0 to 10.0, 0.0 to 900.0)
        for (kmh in listOf(10.0, 15.0, 20.0)) {
            val f = RouteFollower(straight)
            assertNull("$kmh km/h", f.drive(kmh / 3.6, *lanes))
            assertTrue(f.joined)
        }
    }

    @Test fun parallela_alla_strada_giusta_ma_su_un_altra() {
        // Dal parcheggio esce sulla via accanto, a 80 metri, che va dalla stessa parte: non si allontana mai di più.
        val path = arrayOf(60.0 to 0.0, 80.0 to 0.0, 80.0 to 2900.0)
        val seen = RouteFollower(straight) { p, _ -> Geo.distance(p, at(80.0, (p.lat - 45.0) * 111_195)).takeIf { it < 30 } }.drive(10.0, *path)
        assertTrue("con la mappa: $seen s", seen != null && seen <= 8)
        val blind = RouteFollower(straight).drive(10.0, *path)
        assertTrue("senza mappa: $blind s", blind != null && blind <= 30)
    }

    @Test fun chi_parte_dalla_strada_e_la_segue_non_ha_ricalcoli() = assertNull(RouteFollower(straight).drive(10.0, 5.0 to 0.0, 5.0 to 2900.0))

    /** Non c'era mai salito: la strada del percorso non è "lasciata", e il tasto "strada chiusa" vale per quella davanti. */
    @Test fun uscire_da_un_altra_parte_non_e_lasciare_una_strada() {
        var asked: Pair<Int, Ask?>? = null
        lateinit var nav: Navigator
        nav = Navigator({ id, _ -> asked = id to nav.wanted }, object : NavigationListener {})
        var t = 1000L
        nav.start(at(0.0, 2900.0), true, Fix(at(70.0, 0.0), null, 0.0, 5.0, t))
        nav.answer(asked!!.first, straight, t)
        asked = null
        for (m in 10..200 step 10) {
            t += 1000
            nav.onFix(Fix(at(70.0 + m, 0.0), PI / 2, 10.0, 5.0, t))
            if (asked != null) break
        }
        assertEquals("chiede un percorso nuovo", Ask.OFF_ROUTE, asked?.second)
        val trip = nav.tick(t)!!
        assertTrue(trip.offRoute)
        assertFalse("il tasto non deve comparire da solo", trip.leftRoad)
        // Il percorso nuovo parte da lì e va a nord sulla via dove si trova.
        val p = (0..30).map { at(180.0, it * 100.0) }
        nav.answer(asked!!.first, Route(2, p, (0..29).map { Crossing(it * 100.0, it, 2, false, false, false, 10.0) }, listOf(Maneuver(Turn.ARRIVE, 3000.0, p.last()))), t)
        for (m in 10..150 step 10) nav.onFix(Fix(at(180.0, m.toDouble()), 0.0, 10.0, 5.0, t + m * 100L))
        assertFalse(nav.tick(t + 15_000)!!.offRoute)
        val closed = nav.closeRoad(t + 15_000)
        assertNotNull(closed)
        assertFalse("quella davanti", closed!!.left)
        assertTrue(closed.points.all { it.lon > at(170.0, 0.0).lon })
    }
}
