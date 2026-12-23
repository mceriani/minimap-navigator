package it.minimapnav

import kotlin.math.PI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** La voce attaccata al viaggio vero, su un percorso risposto dal motore: Binasco, A7, Pavia nord, Bereguardo. */
class VoiceTripTest {
    private val json = javaClass.getResource("/percorso-vero.json")!!.readText()

    private inner class Car {
        var t = 1_000_000L
        val said = ArrayList<Phrase>()
        var prepared: List<Words> = emptyList()
        val voice = VoiceTrip({ said += it }, { prepared = it })
        private var waiting: Pair<Int, RouteRequest>? = null
        /** Null = una risposta con lo stesso percorso di sempre. */
        var fails: Why? = null
        val nav = Navigator({ id, r -> waiting = id to r }, voice)
        val line = Route.parse(json, 0)!!
        val text get() = said.map { it.words.full }

        fun work() {
            while (true) {
                val (id, r) = waiting ?: return
                waiting = null
                val why = fails ?: if (r.forbid.isNotEmpty()) Why.NO_ROUTE else null
                if (why != null) nav.failed(id, why, t) else nav.answer(id, Route.parse(json, id)!!, t)
            }
        }

        fun start() {
            nav.start(line.points.last(), true, Fix(line.points.first(), null, 0.0, 5.0, t))
            work()
            voice.tick(nav.tick(t), t)
        }

        /** Un secondo di viaggio. Senza [at] il GPS tace. */
        fun second(at: LL?, heading: Double, speed: Double = 15.0) {
            t += 1000
            if (at != null) nav.onFix(Fix(at, heading, speed, 5.0, t))
            work()
            voice.tick(nav.tick(t), t)
            work()
        }

        fun drive(from: Double, to: Double, speed: (Double) -> Double = { 14.0 }) {
            var m = from
            while (m < to) {
                m = minOf(to, m + speed(m))
                line.at(m).let { (p, h) -> second(p, h, speed(m)) }
            }
        }

        /** Lascia il percorso di lato a [m] metri. */
        fun leave(m: Double, seconds: Int) {
            val (p, h) = line.at(m)
            for (k in 1..seconds) Geo.move(p.lat, p.lon, h + PI / 2, k * 15.0).let { second(LL(it.first, it.second), h + PI / 2) }
        }
    }

    @Test fun ilViaggioVeroDallInizioAllArrivo() {
        val c = Car()
        c.start()
        c.drive(0.0, c.line.length) { if (it in 1_900.0..14_600.0) 32.0 else 13.0 }
        println(c.text.joinToString("\n"))
        assertEquals("una frase sul posto per ogni manovra", c.line.plan.size, c.said.count { it.urgent })
        // Il cartello "MILANO - GENOVA" porta in tutti e due i posti: dirne uno solo farebbe pensare alla direzione sbagliata.
        assertTrue(c.text.any { it.endsWith("verso Milano e Genova.") })
        assertTrue("alla rotonda si entra nella provinciale, non in autostrada", c.text.any { it == "Alla rotonda prendi la terza uscita, sulla provinciale trenta verso Abbiategrasso." })
        assertEquals(1, c.text.count { it == VoiceGuide.ARRIVED })
        assertEquals(VoiceGuide.ARRIVED, c.text.last())
        val recorded = VoicePhrases.all().toSet()
        for (p in c.said) assertTrue(p.words.plain, p.words.plain in recorded)
        // Arrivati, la voce tace.
        val n = c.said.size
        repeat(30) { c.second(c.line.points.last(), 0.0, 0.0) }
        assertEquals(n, c.said.size)
    }

    @Test fun iNomiDiTuttoIlViaggioSiPreparanoAllaPartenza() {
        val c = Car()
        c.start()
        assertTrue("${c.prepared}", c.prepared.any { it.full == "Gira a sinistra in via Pavia." })
        c.voice.stop()
        assertTrue(c.prepared.isEmpty())
    }

    @Test fun fuoriStradaSiDiceRicalcoloESenzaReteLoSiDiceUnaVolta() {
        val c = Car()
        c.start()
        c.drive(0.0, 400.0)
        c.said.clear()
        c.fails = Why.NO_ANSWER
        c.leave(400.0, 90)
        // Lontano dalla linea nessuna indicazione del percorso vecchio, e nessuna lamentela a ogni tentativo.
        assertEquals(listOf(VoiceGuide.RECALC, VoiceGuide.NO_ANSWER), c.text)
    }

    @Test fun laPartenzaSenzaReteSiSente() {
        val c = Car()
        c.fails = Why.NO_ANSWER
        c.start()
        assertEquals(listOf(VoiceGuide.NO_ANSWER), c.text)
        c.fails = Why.NO_ROUTE
        repeat(20) { c.second(c.line.points.first(), 0.0, 0.0) }
        assertEquals(listOf(VoiceGuide.NO_ANSWER, VoiceGuide.NO_WAY), c.text)
    }

    @Test fun stradaChiusa() {
        val c = Car()
        c.start()
        c.drive(0.0, 700.0)
        c.said.clear()
        // Il motore conosce una strada sola: si passa lo stesso, ma va detto.
        c.nav.closeRoad(c.t)
        c.second(c.line.at(714.0).first, c.line.at(714.0).second)
        assertEquals(listOf(VoiceGuide.CLOSED, VoiceGuide.CLOSED_ANYWAY), c.text.take(2))
        // Senza rete il percorso nuovo non arriva: lo si dice una volta e si torna a guidare su quello di prima, per tutto il tempo che manca.
        c.said.clear()
        c.fails = Why.NO_ANSWER
        c.nav.closeRoad(c.t)
        c.drive(714.0, 2_500.0)
        assertEquals(listOf(VoiceGuide.CLOSED, VoiceGuide.NO_ANSWER), c.text.take(2))
        assertEquals(1, c.text.count { it == VoiceGuide.NO_ANSWER })
        val turns = c.line.plan.count { it.distanceM in 730.0..2_480.0 }
        assertTrue("servono svolte", turns > 0)
        assertEquals("${c.text}", turns, c.said.count { it.urgent && it.words.plain != VoiceGuide.CLOSED && it.words.plain != VoiceGuide.NO_ANSWER })
        // Quando la rete torna e si passa lo stesso dalla strada chiusa, va ancora detto.
        c.fails = null
        c.drive(2_500.0, 2_800.0)
        assertTrue("${c.text}", VoiceGuide.CLOSED_ANYWAY in c.text)
    }

    @Test fun senzaGpsFuoriDalleGallerie() {
        val c = Car()
        c.start()
        c.drive(0.0, 300.0)
        c.said.clear()
        repeat(20) { c.second(null, 0.0) }
        c.drive(400.0, 414.0)
        repeat(20) { c.second(null, 0.0) }
        assertEquals(1, c.text.count { it == VoiceGuide.GPS_LOST })
        assertFalse(c.said.first().urgent)
    }
}
