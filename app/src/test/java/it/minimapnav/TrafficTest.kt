package it.minimapnav

import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.math.abs
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Le code e la strada più veloce, su strade inventate e con un Google finto: nessuna richiesta vera. */
class TrafficTest {
    // --- Strade inventate, a sud di Pavia: una dritta di 24 km e una che la lascia dopo 6 e ci torna 6 prima della fine

    private fun at(x: Double, y: Double) = LL(45.0 + y / 111_195, 9.0 + x / (111_195 * Math.cos(Math.toRadians(45.0))))

    private fun line(vararg corners: Pair<Int, Int>): List<LL> {
        val out = arrayListOf(at(corners[0].first.toDouble(), corners[0].second.toDouble()))
        for ((a, b) in corners.toList().zipWithNext()) {
            val n = (abs(b.first - a.first) + abs(b.second - a.second)) / 100
            for (k in 1..n) out.add(at(a.first + (b.first - a.first) * k / n.toDouble(), a.second + (b.second - a.second) * k / n.toDouble()))
        }
        return out
    }

    /** Un incrocio ogni 500 metri, a [speed] metri al secondo. */
    private fun route(number: Int, points: List<LL>, speed: Double, road: String, toll: Boolean = false) = Route(number, points,
        (0 until points.size - 1 step 5).map { i ->
            Crossing(DemoRoute.length(points.subList(0, i + 1).ifEmpty { points.take(1) }), i, 2, false, false, toll,
                DemoRoute.length(points.subList(i, minOf(i + 6, points.size))) / speed, if (points[i].lat > 45.001) road else "Via Dritta")
        }, listOf(Maneuver(Turn.ARRIVE, DemoRoute.length(points), points.last())))

    private val straight = line(0 to 0, 24_000 to 0)
    private val around = line(0 to 0, 6_000 to 0, 6_000 to 2_000, 18_000 to 2_000, 18_000 to 0, 24_000 to 0)
    private val main = route(1, straight, 20.0, "")
    private val other = route(2, around, 20.0, "Via Alta")

    /** Un Google finto: passa dalle strade [known], con [queue] secondi di coda tra due punti della strada principale. */
    private inner class Fake(var queue: Double = 0.0, val from: Double = 9_000.0, val to: Double = 12_000.0, val known: List<Route> = listOf(main, other)) : TrafficClock {
        var asked = 0
        var failure: TrafficFailure.Why? = null
        /** Tra questi metri passa da un'altra parte. */
        var aside: ClosedFloatingPointRange<Double>? = null
        /** Va avanti, inverte e torna sulla stessa strada. */
        var turnsBack = false

        /** Metri dall'inizio del punto della strada più vicino a [p]. */
        private fun near(r: Route, p: LL): Double {
            val i = r.points.indices.minByOrNull { Geo.distance(r.points[it], p) }!!
            return ((r.along[i] - 100).toInt()..(r.along[i] + 100).toInt()).map { it.toDouble().coerceIn(0.0, r.length) }.minByOrNull { Geo.distance(r.at(it).first, p) }!!
        }
        private fun on(r: Route, s: List<Stop>) = s.all { p -> r.points.any { Geo.distance(it, p.at) < 80 } }
        private fun leg(r: Route, a: Double, b: Double): LegTime {
            val free = r.timeLeft(a) - r.timeLeft(b)
            val q = if (r.number != main.number) 0.0 else queue * (minOf(b, to) - maxOf(a, from)).coerceAtLeast(0.0) / (to - from)
            var p = Stretches.piece(r, a, b)
            aside?.let { x -> if (r === main && a < x.endInclusive && b > x.start) p = p.map { LL(it.lat + 200 / 111_195.0, it.lon) } }
            if (turnsBack) p = p + p.reversed() + p
            return LegTime(free + q, free, p)
        }

        override fun times(stops: List<Stop>, tolls: Boolean): List<LegTime> {
            asked++
            failure?.let { throw TrafficFailure(it, "prova") }
            assertTrue(stops.size <= 2 + GoogleRoutes.BETWEEN_MAX)
            val r = known.filter { on(it, stops) }.minByOrNull { leg(it, near(it, stops.first().at), near(it, stops.last().at)).seconds } ?: throw TrafficFailure(TrafficFailure.Why.MISSED, "")
            val breaks = stops.filter { !it.via }.map { near(r, it.at) }
            return breaks.zipWithNext().map { (a, b) -> leg(r, a, b) }
        }
    }

    // --- Misura a tratte

    @Test fun laCodaSiContaDoveGooglePassaDallaNostraStrada() {
        val g = Fake(queue = 600.0)
        val m = Stretches.measure(main, 0.0, main.length, g) { false }
        assertEquals(1, g.asked)
        assertEquals(main.seconds + 600, m.seconds, 5.0)
        assertEquals(600.0, m.queueS, 5.0)
        assertEquals(0.0, m.lostShare, 0.0)
        assertEquals(main.length, m.stretches.last().to, 0.0)
        for ((a, b) in m.stretches.zipWithNext()) assertEquals(a.to, b.from, 0.0)
    }

    @Test fun dovePassaAltroveValgonoINostriMinuti() {
        val g = Fake(queue = 600.0).apply { aside = 9_000.0..12_000.0 }
        val m = Stretches.measure(main, 0.0, main.length, g) { false }
        assertEquals("una seconda volta, più fine, e basta", 2, g.asked)
        assertEquals(main.seconds, m.seconds, 5.0)
        assertEquals(0.0, m.queueS, 1.0)
        assertEquals(600.0, m.lostQueueS, 5.0)
        assertTrue("perso ${m.lostShare}", m.lostShare in 0.1..0.25)
        assertEquals(Queues.FREE_MAYBE, Queues.of(m, false))
        for ((a, b) in m.stretches.zipWithNext()) assertEquals(a.to, b.from, 0.0)
    }

    @Test fun chiInverteNonFaLaNostraStrada() {
        val m = Stretches.measure(main, 0.0, main.length, Fake(queue = 600.0).apply { turnsBack = true }) { false }
        assertFalse(m.google)
        assertEquals(main.seconds, m.seconds, 1.0)
    }

    @Test fun lineeUguali() {
        fun moved(l: List<LL>, m: Double) = l.map { LL(it.lat + m / 111_195, it.lon) }
        assertTrue(Lines.same(straight, moved(straight, 15.0)))
        assertFalse(Lines.same(straight, moved(straight, 60.0)))
        assertFalse(Lines.same(straight, around))
        assertFalse(Lines.same(straight, emptyList()))
        // Un giro di 200 metri attorno a un isolato, su 3 km.
        assertFalse(Lines.same(line(0 to 0, 3_000 to 0), line(0 to 0, 1_000 to 0, 1_000 to 200, 1_200 to 200, 1_200 to 0, 3_000 to 0)))
    }

    // --- Che cosa si scrive

    private fun measured(vararg s: Triple<Double, Double, Boolean>) =
        Measured(s.mapIndexed { i, (ours, queue, same) -> Stretch(i.toDouble(), i + 1.0, ours, LegTime(ours + queue, ours, emptyList()), same) })

    @Test fun coloreEAvviso() {
        assertEquals(Queues.MISSING, Queues.of(null, false))
        assertEquals(Queues.FREE, Queues.of(measured(Triple(1000.0, 200.0, true)), false))
        assertEquals(Queues.LATE, Queues.of(measured(Triple(1000.0, 300.0, true)), false))
        // Rossa resta rossa finché la coda non è quasi finita.
        assertEquals(Queues.LATE, Queues.of(measured(Triple(1000.0, 200.0, true)), true))
        assertEquals(Queues.FREE, Queues.of(measured(Triple(1000.0, 170.0, true)), true))
        assertEquals(Queues.LATE_MORE, Queues.of(measured(Triple(1000.0, 300.0, true), Triple(10.0, 300.0, false)), false))
        assertEquals(Queues.LATE_PART, Queues.of(measured(Triple(1000.0, 300.0, true), Triple(60.0, 0.0, false)), false))
        assertEquals(Queues.FREE_PART, Queues.of(measured(Triple(1000.0, 0.0, true), Triple(60.0, 0.0, false)), false))
        assertEquals(Queues.FREE, Queues.of(measured(Triple(1000.0, 0.0, true), Triple(40.0, 0.0, false)), false))
        assertEquals(Queues.MAYBE, Queues.of(measured(Triple(1000.0, 300.0, false)), false))
        assertEquals(Queues.MISSING, Queues.of(measured(Triple(1000.0, 0.0, false)), false))
        for (q in Queues.values()) assertEquals(q.google || q.alert, q.label == "Google Maps")
    }

    // --- Il viaggio

    private class Ride(override var tolls: Boolean = true, override var busy: Boolean = false, val at: () -> LL) : Traffic.Ride {
        var shut: ((Route) -> Boolean)? = null
        override fun request() = RouteRequest(at(), null, LL(45.0, 9.3), tolls)
        override fun closed() = shut
    }

    private var now = 1_000_000L
    private var done = 0.0
    private var left = 150
    private val engineAsked = ArrayList<RouteRequest>()
    private var candidate: Route? = other

    /** Il motore dà la strada diversa solo se gli si pesa abbastanza quella di adesso, da dove si è. */
    private fun traffic(g: TrafficClock) = Traffic(g, { q -> engineAsked.add(q); candidate?.let { c -> from(c, done) } }, { left }, { it() }, { it() }).apply { on = true }

    private fun from(r: Route, m: Double): Route {
        val p = Stretches.piece(r, m, r.length)
        return route(r.number, p, 20.0, "Via Alta", r.hasTolls)
    }

    private fun trip(r: Route = main, off: Boolean = false) = r.at(done).let { (p, h) ->
        Trip(r, done, p, h, 20.0, null, null, r.length - done, r.timeLeft(done), off, false)
    }
    private val ride = Ride { main.at(done).first }

    @Test fun spentoNonChiedeNiente() {
        val g = Fake(600.0)
        val t = traffic(g).apply { on = false }
        t.tick(trip(), ride, now)
        assertEquals(0, g.asked)
        assertEquals(Queues.OFF, t.queues)
        assertEquals(main.seconds, t.leftS(trip(), now), 0.0)
    }

    @Test fun oraConLeCodeEFermaTraDueControlli() {
        candidate = null
        val g = Fake(600.0)
        val t = traffic(g)
        t.tick(trip(), ride, now)
        assertEquals(Queues.LATE, t.queues)
        assertEquals(main.seconds + 600, t.leftS(trip(), now), 5.0)
        val asked = g.asked
        // Un minuto dopo: stessa ora di arrivo, nessuna richiesta.
        now += 60_000; done += 1_200
        t.tick(trip(), ride, now)
        assertEquals(asked, g.asked)
        assertEquals(main.seconds + 540, t.leftS(trip(), now), 5.0)
        // Fermi in coda: persi due minuti si guarda subito.
        now += 125_000
        t.tick(trip(), ride, now)
        assertTrue(g.asked > asked)
    }

    @Test fun ogniCinqueMinutiEMaiNegliUltimi() {
        candidate = null
        val g = Fake()
        val t = traffic(g)
        while (done < main.length) { t.tick(trip(), ride, now); now += 1_000; done += 20 }
        // 20 minuti: all'inizio, a 5, a 10, a 15. La ricerca chiede in più solo quanto ci mette Google da solo, ogni 10 minuti.
        assertTrue("${g.asked}", g.asked in 4..6)
    }

    @Test fun quandoNonServeNonSiChiede() {
        val g = Fake(600.0)
        val t = traffic(g)
        t.tick(trip(off = true), ride, now)
        t.tick(trip(), Ride(busy = true) { main.at(0.0).first }, now)
        assertEquals(0, g.asked)
        assertEquals(Queues.MISSING, t.queues)
    }

    @Test fun senzaReteLOraVecchiaValeDieciMinuti() {
        candidate = null
        val g = Fake(600.0)
        val t = traffic(g)
        t.tick(trip(), ride, now)
        g.failure = TrafficFailure.Why.MISSED
        repeat(9) { now += 60_000; done += 1_000; t.tick(trip(), ride, now); assertEquals(Queues.LATE, t.queues) }
        now += 61_000
        t.tick(trip(), ride, now)
        assertEquals(Queues.MISSING, t.queues)
        assertEquals(main.timeLeft(done), t.leftS(trip(), now), 0.0)
        assertEquals("", t.trouble)
    }

    @Test fun chiaveRifiutataSiSmetteESiDice() {
        val g = Fake().apply { failure = TrafficFailure.Why.REFUSED }
        val t = traffic(g)
        repeat(20) { t.tick(trip(), ride, now); now += 300_000 }
        assertEquals(1, g.asked)
        assertTrue(t.trouble.isNotEmpty())
        t.stop()
        assertEquals("", t.trouble)
    }

    @Test fun strada_piu_veloce_proposta_e_accettata() {
        done = 1_000.0
        val g = Fake(900.0)
        val t = traffic(g)
        t.tick(trip(), ride, now)
        val o = t.offer!!
        // Il giro è lungo 4 km in più, 200 secondi: si guadagnano 700 secondi.
        assertEquals(700.0, o.gainS, 15.0)
        assertEquals(6_000.0, o.forkM, 10.0)
        assertEquals("Via Alta", o.by)
        assertTrue(Geo.distance(o.rejoin, at(18_000.0, 0.0)) < 1)
        assertEquals(0, o.toll)
        assertEquals("Strada più veloce: 11 minuti in meno", FasterBox.title(o))
        assertEquals(9, engineAsked.size)
        assertEquals(listOf(1.5) + List(8) { 4.0 }, engineAsked.map { it.avoid.single().factor })
        // Solo vertici veri: con altri punti il motore ignora il peso senza dirlo.
        for (q in engineAsked) assertTrue(q.avoid.single().points.all { it in main.points })
        assertTrue("${g.asked} richieste", g.asked <= 8)
        assertEquals(o, t.accept())
        assertNull(t.offer)
    }

    /** Quella strada Google l'ha appena cronometrata per proporla: l'ora è subito quella, senza chiedere altro. */
    @Test fun dopoCambiaLOraESubitoQuellaMisurata() {
        // Tutta la coda sul pezzo che si lascia, e poi una cominciata 2 km prima del bivio: 300 secondi restano anche cambiando.
        for ((g, stays) in listOf(Fake(900.0) to 0.0, Fake(1200.0, 4_000.0, 12_000.0) to 300.0)) {
            now = 1_000_000L; done = 1_000.0
            val t = traffic(g)
            t.tick(trip(), ride, now)
            val o = t.offer!!
            val asked = g.asked
            val arrival = now / 1000.0 + o.route.seconds + stays
            now += 10_000; done = 200.0
            t.accept()
            t.tick(trip(o.route), ride, now)
            assertEquals("nessuna richiesta in più", asked, g.asked)
            println("dopo Cambia: ${t.queues}, mancano ${t.leftS(trip(o.route), now)} s, giusti ${arrival - now / 1000.0}, coperto ${1 - o.measured!!.lostShare}")
            assertEquals(if (stays > 0) Queues.LATE else Queues.FREE, t.queues)
            assertEquals(arrival, now / 1000.0 + t.leftS(trip(o.route), now), 30.0)
            // La misura dopo arriva quando sarebbe arrivata: cinque minuti dopo quella.
            now += 280_000; done += 5_600
            t.tick(trip(o.route), ride, now)
            assertEquals(asked, g.asked)
            now += 11_000; done += 220
            t.tick(trip(o.route), ride, now)
            assertTrue(g.asked > asked)
        }
    }

    @Test fun dopoCambiaSeLaMisuraNonBastaSiRifaSubito() {
        for (old in listOf(true, false)) {
            now = 1_000_000L; done = 1_000.0
            val g = Fake(900.0).apply { if (!old) aside = 18_300.0..24_000.0 }
            var waiting: (() -> Unit)? = null
            val t = Traffic(g, { from(other, done) }, { 150 }, { waiting = it }, { it() }).apply { on = true }
            t.tick(trip(), ride, now)
            // Una ricerca lenta: quando arriva la proposta la misura ha già più di due minuti.
            if (old) now += 121_000
            waiting!!()
            waiting = null
            val o = t.offer!!
            assertEquals("copre abbastanza", old, o.sure)
            val asked = g.asked
            done = 0.0
            t.accept()
            t.tick(trip(o.route), ride, now)
            waiting!!()
            println("dopo Cambia, misura ${if (old) "vecchia" else "che copre poco"}: ${g.asked - asked} richieste, ${t.queues}")
            assertTrue("${g.asked - asked}", g.asked - asked in 1..2)
            assertTrue(t.queues.google)
        }
    }

    /** Un ricalcolo arrivato al posto della strada accettata non ne prende la misura. */
    @Test fun dopoCambiaUnAltroPercorsoNonHaQuellaMisura() {
        done = 1_000.0
        val g = Fake(900.0)
        val t = traffic(g)
        t.tick(trip(), ride, now)
        val o = t.accept()!!
        val asked = g.asked
        now += 1_000
        t.tick(trip(from(other, done)), ride, now)
        t.tick(trip(o.route), ride, now)
        assertEquals(asked, g.asked)
        assertEquals(Queues.MISSING, t.queues)
    }

    /** Una ricerca finita senza trovare non si ripete per la stessa coda; una rimasta a metà sì. */
    @Test fun laRicercaRimastaAMetaSiRifa() {
        for (how in listOf("finita", "fermata", "fermata alla misura", "senza risposta", "Google muto")) {
            now = 1_000_000L; done = 1_000.0
            val g = Fake(900.0)
            var asked = 0
            var broken = how != "finita"
            val mine = Ride { main.at(done).first }
            var t: Traffic? = null
            fun recalculate() { mine.busy = true; t!!.tick(trip(), mine, now); broken = false }
            val clock = TrafficClock { s, tolls ->
                if (broken && g.asked >= 2 && how == "Google muto") throw TrafficFailure(TrafficFailure.Why.MISSED, "")
                g.times(s, tolls).also { if (broken && how == "fermata alla misura" && g.asked == 3) recalculate() }
            }
            t = Traffic(clock, {
                asked++
                if (broken && asked == 3 && how == "fermata") recalculate()
                if (broken && how == "senza risposta") throw RouteFailure(Why.NO_ANSWER, "prova")
                // Con le candidate da cronometrare solo dove la prova ne ha bisogno: negli altri casi non c'è niente di meglio.
                if (how == "Google muto" || how == "fermata alla misura") from(other, done) else null
            }, { 150 }, { it() }, { it() }).apply { on = true }
            t.tick(trip(), mine, now)
            assertNull(how, t.offer)
            assertTrue(asked > 0)
            broken = false
            mine.busy = false
            val before = asked
            // Dieci minuti dopo, fermi nella stessa coda.
            now += 601_000
            t.tick(trip(), mine, now)
            assertEquals(how, how != "finita", asked > before)
        }
    }

    @Test fun lePesateNonDipendonoDallaCoda() {
        done = 1_000.0
        traffic(Fake(900.0)).tick(trip(), ride, now)
        val first = engineAsked.map { it.json() }
        engineAsked.clear()
        traffic(Fake(900.0, 13_000.0, 16_000.0)).tick(trip(), ride, now)
        assertEquals(first, engineAsked.map { it.json() })
    }

    @Test fun ignorataSparisceENonTorna() {
        done = 1_000.0
        val t = traffic(Fake(900.0))
        t.tick(trip(), ride, now)
        assertNotNull(t.offer)
        repeat(20) { now += 1_000; done += 20; t.tick(trip(), ride, now) }
        assertNotNull(t.offer)
        now += 1_000
        t.tick(trip(), ride, now)
        assertNull(t.offer)
        now += 600_000
        t.tick(trip(), ride, now)
        assertNull(t.offer)
    }

    @Test fun troppoVicinoAlBivioNonSiPropone() {
        done = 5_400.0
        val t = traffic(Fake(900.0))
        t.tick(trip(), ride, now)
        now += 200
        t.tick(trip(), ride, now)
        assertNull(t.offer)
    }

    @Test fun senzaPedaggiEConStradaChiusa() {
        done = 1_000.0
        candidate = route(2, around, 20.0, "Via Alta", toll = true)
        ride.tolls = false
        val t = traffic(Fake(900.0))
        t.tick(trip(), ride, now)
        assertNull("con pedaggio, ma sono spenti", t.offer)
        ride.tolls = true
        val paid = traffic(Fake(900.0)).also { it.tick(trip(), ride, now) }.offer!!
        assertEquals(1, paid.toll)
        assertEquals("Passa da Via Alta, con pedaggio", FasterBox.about(paid))
        candidate = other
        ride.shut = { true }
        val s = traffic(Fake(900.0))
        s.tick(trip(), ride, now)
        assertNull("passa dalla strada chiusa", s.offer)
    }

    @Test fun pocoGuadagnoNonSiCerca() {
        done = 1_000.0
        val t = traffic(Fake(300.0))
        t.tick(trip(), ride, now)
        assertNull(t.offer)
        assertEquals("il giro farebbe guadagnare meno di 3 minuti", 0, engineAsked.size)
    }

    @Test fun conPocheRichiesteSoloLOra() {
        done = 1_000.0
        left = 39
        val g = Fake(900.0)
        val t = traffic(g)
        t.tick(trip(), ride, now)
        assertEquals(1, g.asked)
        assertEquals(0, engineAsked.size)
        assertEquals(Queues.LATE, t.queues)
    }

    @Test fun percorsoNuovoOraNuova() {
        val g = Fake(600.0)
        val t = traffic(g).also { it.tick(trip(), ride, now) }
        g.failure = TrafficFailure.Why.MISSED
        now += 1_000
        t.tick(trip(other), ride, now)
        assertEquals(Queues.MISSING, t.queues)
        assertEquals(other.seconds, t.leftS(trip(other), now), 0.0)
    }

    /**
     * Chi va per conto suo fa ricalcolare ogni 30 secondi per dieci minuti: ogni volta la stessa strada, da dove si è. Dice a che ora si è chiesto a Google, una
     * volta per richiesta. Con [queue] c'è una strada più veloce da proporre, che si rifiuta o si lascia lì.
     */
    private fun storm(queue: Double, refuse: Boolean): List<Long> {
        val long = route(1, line(0 to 0, 60_000 to 0), 20.0, "")
        val high = route(2, line(0 to 0, 6_000 to 0, 6_000 to 2_000, 54_000 to 2_000, 54_000 to 0, 60_000 to 0), 20.0, "Via Alta")
        val g = Fake(queue, 30_000.0, 33_000.0, listOf(long, high))
        val times = ArrayList<Long>()
        var far = 0.0
        val t = Traffic({ s, tolls -> times.add(now); g.times(s, tolls) }, { from(high, far) }, { 150 }, { it() }, { it() }).apply { on = true }
        val ride = Ride { long.at(far).first }
        repeat(20) {
            val r = from(long, far)
            repeat(30) { s ->
                val before = times.size
                val x = r.at(s * 20.0)
                val trip = Trip(r, s * 20.0, x.first, x.second, 20.0, null, null, r.length - s * 20, r.timeLeft(s * 20.0), false, false)
                t.tick(trip, ride, now)
                if (s == 0 && times.size == before) {
                    assertEquals("la strada nuova non è misurata, e si dice", Queues.MISSING, t.queues)
                    assertEquals(trip.leftS, t.leftS(trip, now), 0.0)
                }
                if (refuse) t.refuse()
                now += 1_000; far += 20
            }
        }
        return times
    }

    @Test fun iRicalcoliNonConsumanoLeRichieste() {
        for ((queue, refuse) in listOf(0.0 to false, 900.0 to true, 900.0 to false)) {
            val times = storm(queue, refuse)
            println("20 ricalcoli in 10 minuti, coda $queue, rifiuta $refuse: ${times.size} richieste")
            assertTrue("${times.size}", times.size in 5..15)
            for ((a, b) in times.distinct().zipWithNext()) assertTrue("due minuti tra un controllo e l'altro", b - a >= 120_000)
        }
    }

    @Test fun unViaggioNuovoChiedeSubito() {
        val g = Fake(600.0)
        val t = traffic(g).also { it.tick(trip(), ride, now) }
        val asked = g.asked
        now += 1_000
        t.stop()
        t.tick(trip(other), ride, now)
        assertTrue(g.asked > asked)
    }

    /** La risposta a una domanda vecchia non deve cambiare niente. */
    @Test fun rispostaInRitardoSiButta() {
        val waiting = ArrayList<() -> Unit>()
        val t = Traffic(Fake(600.0), { null }, { 150 }, { waiting.add(it) }, { it() }).apply { on = true }
        t.tick(trip(), ride, now)
        t.stop()
        waiting.forEach { it() }
        assertEquals(Queues.OFF, t.queues)
        assertEquals(main.seconds, t.leftS(trip(), now), 0.0)
    }

    /** Dopo che si spegne il traffico, finisce il viaggio o serve un ricalcolo non parte più nessuna richiesta, a qualunque punto fosse il lavoro. */
    @Test fun fermatoNonChiedePiuNiente() {
        done = 1_000.0
        for (aside in listOf(null, 9_000.0..12_000.0)) for ((how, stop) in listOf<Pair<String, (Traffic, Ride) -> Unit>>("spento" to { t, _ -> t.on = false }, "finito" to { t, _ -> t.stop() },
            "ricalcolo" to { t, r -> r.busy = true; t.tick(trip(), r, now) })) {
            var all = 0
            var stopAt = 0
            do {
                val g = Fake(900.0).apply { this.aside = aside }
                val mine = Ride { main.at(done).first }
                var t: Traffic? = null
                val clock = TrafficClock { s, tolls -> g.times(s, tolls).also { if (g.asked == stopAt) stop(t!!, mine) } }
                var waiting: (() -> Unit)? = null
                t = Traffic(clock, { from(other, done) }, { 150 }, { waiting = it }, { it() }).apply { on = true }
                t.tick(trip(), mine, now)
                // Con 0 si ferma prima ancora che il lavoro cominci.
                if (stopAt == 0 && all == 0) { all = -1; stop(t, mine); waiting!!(); assertEquals(how, 0, g.asked); stopAt = 1; continue }
                waiting!!()
                if (g.asked < stopAt) break
                assertEquals("$how dopo la richiesta $stopAt", stopAt, g.asked)
                stopAt++
            } while (true)
            println("$how, Google ${if (aside == null) "sulla nostra strada" else "in parte altrove"}: fermato dopo ognuna delle ${stopAt - 1} richieste, nessuna in più")
            assertTrue("$stopAt", stopAt > 3)
        }
    }

    @Test fun seIlRicalcoloNonArrivaSiRiprovaPresto() {
        candidate = null
        val g = Fake(600.0)
        var waiting: (() -> Unit)? = null
        val t = Traffic(g, { null }, { 150 }, { waiting = it }, { it() }).apply { on = true }
        t.tick(trip(), ride, now)
        ride.busy = true
        t.tick(trip(), ride, now)
        waiting!!()
        assertEquals(0, g.asked)
        ride.busy = false
        now += 121_000
        t.tick(trip(), ride, now)
        waiting!!()
        assertTrue(g.asked > 0)
        assertEquals(Queues.LATE, t.queues)
    }

    // --- Cambiare strada

    @Test fun cambiaPassaAllaStradaNuovaSenzaTornareIndietro() {
        var id = 0
        val asked = ArrayList<RouteRequest>()
        val ready = ArrayList<Pair<Route, Ask>>()
        val nav = Navigator({ n, q -> id = n; asked.add(q) }, object : NavigationListener {
            override fun routeReady(route: Route, why: Ask, closedAnyway: Boolean) { ready.add(route to why) }
        })
        fun fix(x: Double, y: Double, s: Int, h: Double = Math.PI / 2) = Fix(at(x, y), h, 20.0, 5.0, s * 1000L)
        nav.start(at(24_000.0, 0.0), true, fix(0.0, 0.0, 0))
        nav.answer(id, main, 0)
        for (s in 1..50) nav.onFix(fix(s * 20.0, 0.0, s))
        done = 1_000.0
        val o = traffic(Fake(900.0)).also { it.tick(nav.tick(50_000), ride, now) }.offer!!
        assertTrue(nav.switchTo(o.route, o.leaves, o.rejoin))
        assertEquals(o.route to Ask.CHANGED, ready.last())
        assertEquals("nessuna richiesta: la strada c'era già", 1, asked.size)
        // Sbaglia e tira dritto: il ricalcolo ricorda che quel pezzo non lo si vuole.
        for (s in 51..330) nav.onFix(fix(s * 20.0, 0.0, s))
        assertEquals(2, asked.size)
        assertEquals(listOf(1.5), asked[1].avoid.map { it.factor })
        // Passato il punto in cui le due strade si ritrovano, non serve più.
        for (s in 331..950) nav.onFix(fix(s * 20.0, 0.0, s))
        assertTrue(nav.request()!!.avoid.isEmpty())
    }

    @Test fun cambiaTroppoTardi() {
        var id = 0
        val nav = Navigator({ n, _ -> id = n }, object : NavigationListener {})
        nav.start(at(24_000.0, 0.0), true, Fix(at(8_000.0, 0.0), Math.PI / 2, 20.0, 5.0, 0))
        nav.answer(id, main, 0)
        assertFalse(nav.switchTo(other, Avoid(straight, 1.5), at(18_000.0, 0.0)))
        assertEquals(main, nav.route)
    }

    // --- Richieste a Google

    @Test fun conteggioDelGiorno() {
        var saved: String? = null
        // 30 dicembre 2026, 07:59 UTC: in California sono le 23:59 del 29.
        var t = 1_798_617_540_000L
        val q = TrafficQuota({ saved }, { saved = it }, { t })
        assertEquals(150, q.left)
        repeat(150) { assertTrue(q.take()) }
        assertFalse(q.take())
        assertEquals("si legge anche dopo aver chiuso l'app", 0, TrafficQuota({ saved }, {}, { t }).left)
        t += 120_000
        assertEquals(150, q.left)
        q.finish()
        assertFalse(q.take())
    }

    private class Server(val code: Int, val text: String, val more: String = "") {
        val socket = ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${socket.localPort}/x"
        @Volatile var head = ""
        @Volatile var body = ""
        init {
            thread(isDaemon = true) {
                try { while (true) socket.accept().use { s ->
                    val i = s.getInputStream().bufferedReader()
                    val h = generateSequence { i.readLine()?.takeIf { it.isNotEmpty() } }.toList()
                    head = h.joinToString("\n")
                    val n = h.first { it.startsWith("Content-Length", true) }.substringAfter(":").trim().toInt()
                    val c = CharArray(n)
                    var k = 0
                    while (k < n) k += i.read(c, k, n - k)
                    body = String(c)
                    s.getOutputStream().write("HTTP/1.1 $code X\r\n${more}Content-Length: ${text.length}\r\nConnection: close\r\n\r\n$text".toByteArray())
                } } catch (e: java.io.IOException) { }
            }
        }
    }

    private val answer = """{"routes":[{"legs":[{"duration":"165s","staticDuration":"100s","polyline":{"encodedPolyline":"_p~iF~ps|U_ulLnnqC_mqNvxq`@"}}]}]}"""
    private val two = listOf(Stop(at(0.0, 0.0), 0.0), Stop(at(10.0, 0.0), null, true), Stop(at(100.0, 0.0), 1.0))
    private fun google(s: Server, quota: TrafficQuota) = GoogleRoutes(s.url, quota, { "chiave-finta" }) { c, k -> c.setRequestProperty("X-Goog-Api-Key", k) }
    private fun quota() = TrafficQuota({ null }, { })

    @Test fun richiestaERisposta() {
        val s = Server(200, answer)
        val l = google(s, quota()).times(two, true).single()
        assertEquals(165.0, l.seconds, 0.0)
        assertEquals(100.0, l.freeSeconds, 0.0)
        assertEquals(LL(38.5, -120.2), l.points[0])
        assertEquals(3, l.points.size)
        val b = JSONObject(s.body)
        assertEquals("TRAFFIC_AWARE_OPTIMAL", b.getString("routingPreference"))
        assertTrue(b.getJSONArray("intermediates").getJSONObject(0).getBoolean("via"))
        assertEquals(57, b.getJSONObject("destination").getJSONObject("location").getInt("heading"))
        assertFalse(b.has("routeModifiers"))
        assertTrue(s.head, "X-Goog-Api-Key: chiave-finta" in s.head && "routes.legs.duration,routes.legs.staticDuration,routes.legs.polyline.encodedPolyline" in s.head)
        assertFalse("la chiave non va nell'indirizzo", "chiave-finta" in s.head.lines()[0])
    }

    @Test fun rispostaStorta() {
        fun why(code: Int, text: String, more: String = "") = try { google(Server(code, text, more), quota()).times(two, true); null } catch (e: TrafficFailure) {
            assertFalse("${e.message}", "SEGRETO" in "${e.message}")
            e.why
        }
        assertEquals(TrafficFailure.Why.REFUSED, why(403, "SEGRETO"))
        assertEquals(TrafficFailure.Why.REFUSED, why(400, "SEGRETO"))
        assertEquals(TrafficFailure.Why.FINISHED, why(429, "SEGRETO"))
        assertEquals(TrafficFailure.Why.MISSED, why(500, "SEGRETO"))
        for (t in listOf("", "{}", "SEGRETO", """{"routes":[]}""", answer.replace("165s", "SEGRETO"), answer.replace("_p~iF~ps|U_ulLnnqC_mqNvxq`@", "_p~iF~")))
            assertEquals(t, TrafficFailure.Why.MISSED, why(200, t))
        // Un rimando porterebbe la chiave da un'altra parte: non si segue.
        val away = Server(200, answer)
        assertEquals(TrafficFailure.Why.MISSED, why(302, "", "Location: ${away.url}\r\n"))
        assertEquals("", away.head)
    }

    @Test fun finiteLeRichiesteNonSiSpedisce() {
        val s = Server(200, answer)
        var saved: String? = null
        val q = TrafficQuota({ saved }, { saved = it })
        q.finish()
        try { google(s, q).times(two, true); fail() } catch (e: TrafficFailure) { assertEquals(TrafficFailure.Why.FINISHED, e.why) }
        assertEquals("", s.head)
    }
}
