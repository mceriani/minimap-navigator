package it.minimapnav

import kotlin.math.cos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * L'auto è su una strada che il motore non conosce: appena aperta, in un porto, in un cantiere. Ogni percorso nuovo comincia sulla strada più vicina
 * tra quelle che conosce, e l'auto non lo segue mai: richiederlo di continuo cambierebbe linea e indicazioni ogni pochi secondi.
 */
class UnknownRoadTest {
    private fun at(east: Double, north: Double) = LL(45.0 + north / 111_195, 9.0 + east / (111_195 * cos(Math.toRadians(45.0))))

    /** Una strada verso nord a [east] metri, con un bivio ogni 100 metri; se c'è [turnAt], lì la strada gira a est. */
    private fun road(number: Int, east: Double, north: Double, turnAt: Double? = null): Route {
        val p = (0..50).map { val m = it * 20.0; if (turnAt == null || m <= turnAt) at(east, north + m) else at(east + m - turnAt, north + turnAt) }
        return Route(number, p, (0 until 50 step 5).map { Crossing(it * 20.0, it, 2, false, false, false, 10.0) }, listOf(Maneuver(Turn.ARRIVE, 1000.0, p.last())))
    }

    /** Un'auto che va a nord a 72 all'ora. Il motore risponde dopo due secondi con [engine], che sa dov'era l'auto alla richiesta. */
    private inner class Drive(val engine: (Int, Double) -> Route) {
        var t = 1_000_000L
        var north = 0.0
        val asks = ArrayList<Long>()
        val offers = ArrayList<Long>()
        private var pending: Triple<Long, Int, Double>? = null
        private val offer = ClosedOffer()
        val nav = Navigator({ id, _ ->
            pending = Triple(t + 2000, id, north)
            asks.add(t)
        }, object : NavigationListener {})

        init {
            nav.start(at(0.0, 60_000.0), true, Fix(at(0.0, 0.0), 0.0, 20.0, 5.0, t))
        }

        fun go(seconds: Int, engine: (Int, Double) -> Route = this.engine): Drive {
            repeat(seconds) {
                t += 1000
                north += 20
                nav.onFix(Fix(at(0.0, north), 0.0, 20.0, 5.0, t))
                pending?.let { (at, id, from) ->
                    if (t >= at) {
                        pending = null
                        nav.answer(id, engine(id, from), t)
                    }
                }
                val shown = offer.side
                nav.tick(t)?.let { offer.tick(it.leftRoad, it.route.number, it.now?.turn, t) }
                if (shown == 0 && offer.side != 0) offers.add(t)
            }
            return this
        }

        fun gaps() = asks.zipWithNext { a, b -> (b - a) / 1000 }
    }

    private val beside = { id: Int, from: Double -> road(id, 100.0, from) }

    @Test fun su_una_strada_sconosciuta_richiede_sempre_piu_di_rado() {
        val d = Drive(beside).go(300)
        val gaps = d.gaps()
        assertTrue("i primi due subito: $gaps", gaps.take(2).all { it <= 25 })
        assertEquals("poi sempre più di rado", listOf(15L, 30L, 60L, 60L), gaps.drop(2).take(4))
        assertEquals("il tasto non compare: non ha lasciato nessuna strada", emptyList<Long>(), d.offers)
    }

    @Test fun chi_lascia_il_percorso_per_una_strada_sconosciuta_non_vede_il_tasto_di_continuo() {
        // Il primo percorso è sotto l'auto e dopo 200 metri gira: lei va dritta sulla strada nuova.
        var first = true
        val d = Drive { id, from -> if (first) road(id, 0.0, from, 200.0).also { first = false } else beside(id, from) }.go(300)
        // Quando esce, e di nuovo se ignora il primo percorso nuovo: potrebbe aver trovato chiuso. Dopo basta.
        val after = d.offers.map { (it - 1_000_000L) / 1000 }
        assertTrue("$after", after.size in 1..2 && after.last() < 45)
        assertTrue("${d.gaps()}", d.asks.size <= 10)
    }

    @Test fun incrociare_la_linea_non_basta_per_ricominciare() {
        // Una linea che attraversa di sbieco la strada dell'auto, poco più avanti.
        val crossing = { id: Int, from: Double ->
            val p = (0..50).map { at(-100.0 + it * 14, from + it * 14 + 100) }
            Route(id, p, (0 until 50 step 5).map { Crossing(it * 19.8, it, 2, false, false, false, 10.0) }, listOf(Maneuver(Turn.ARRIVE, 990.0, p.last())))
        }
        val d = Drive(crossing).go(300)
        assertTrue("${d.gaps()}", d.asks.size <= 10)
    }

    @Test fun tornata_su_una_strada_conosciuta_riparte_da_capo() {
        val d = Drive(beside).go(200)
        // Adesso il motore conosce la strada: il percorso è sotto l'auto, che lo segue e dopo 300 metri tira dritto.
        val known = { id: Int, from: Double -> road(id, 0.0, from, 300.0) }
        d.go(75, known)
        assertTrue(d.nav.follower!!.followed)
        val before = d.asks.size
        d.go(60, known)
        assertTrue("${d.gaps()}", d.gaps().drop(before - 1).all { it <= 25 } && d.asks.size - before >= 2)
    }

    @Test fun chi_ignora_i_ricalcoli_su_strade_conosciute_li_riceve_sempre_subito() {
        val d = Drive { id, from -> road(id, 0.0, from, 100.0) }.go(300)
        assertTrue("${d.gaps()}", d.gaps().all { it <= 25 })
        assertFalse(d.offers.isEmpty())
    }
}
