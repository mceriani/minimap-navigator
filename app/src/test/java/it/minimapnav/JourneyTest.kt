package it.minimapnav

import java.io.File
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** I pezzi piccoli del viaggio vero: la freccia che scorre, le destinazioni recenti, i semafori del percorso, il nome sotto la distanza. */
class JourneyTest {
    /** Guida a [v] metri al secondo: il GPS arriva ogni secondo, in ritardo e un po' sbagliato; lo schermo si ridisegna 50 volte. */
    @Test fun freccia_scorre_senza_scatti() {
        val g = Glide()
        val v = 25.0
        var last = 0.0
        var seen = 0.0
        var seenAt = 0.0
        for (i in 0 until 3000) {
            val t = i / 50.0
            if (i % 50 == 0) { seenAt = t; seen = v * t + listOf(4.0, -5.0, 2.0, -3.0)[i / 50 % 4] }
            val m = g.step(seen, t - seenAt, v, 0.02)
            assertTrue("passo di ${m - last} a $t s", m - last in 0.0..1.0)
            assertTrue("errore di ${m - v * t} a $t s", abs(m - v * t) < 8)
            last = m
        }
    }

    @Test fun freccia_ferma_non_torna_indietro_per_il_gps_che_balla() {
        val g = Glide()
        g.reset(100.0)
        repeat(200) { g.step(if (it / 50 % 2 == 0) 92.0 else 97.0, 0.5, 0.0, 0.02) }
        assertEquals(100.0, g.m, 0.001)
        // Un errore vero invece si corregge, e da lontano ci si va di colpo.
        repeat(200) { g.step(60.0, 0.5, 0.0, 0.02) }
        assertTrue(g.m < 80)
        assertEquals(5000.0, g.step(5000.0, 0.0, 10.0, 0.02), 0.001)
    }

    @Test fun senza_notizie_la_freccia_si_ferma() {
        val g = Glide()
        for (i in 1..1000) g.step(0.0, i * 0.02, 20.0, 0.02)
        assertEquals(60.0, g.m, 2.0)
    }

    @Test fun destinazioni_recenti() {
        val lodi = Place("Lodi", "", LL(45.31, 9.5))
        val roma = Place("Via Roma 1", "Comazzo \"alto\"", LL(45.44, 9.46), "1")
        val other = Place("Via Roma 1", "Lodi", LL(45.31, 9.5))
        var l = Recents.with(emptyList(), lodi)
        l = Recents.with(l, roma)
        l = Recents.with(l, other)
        assertEquals(listOf(other, roma, lodi), l)
        assertEquals(listOf(lodi, other, roma), Recents.with(l, Place("Lodi", "", LL(45.3101, 9.5001))).map { if (it.name == "Lodi") lodi else it })
        val back = Recents.read(Recents.write(l))
        assertEquals(l.map { it.name to it.where }, back.map { it.name to it.where })
        assertEquals(l.map { it.at }, back.map { it.at })
        for (bad in listOf(null, "", "ciao", "{}", "[1]", "[{\"name\":\"x\"}]")) assertEquals(0, Recents.read(bad).size)
        assertEquals(12, (1..30).fold(emptyList<Place>()) { a, i -> Recents.with(a, Place("$i", "", LL(45.0, i / 10.0))) }.size)
    }

    /** Su un viaggio lungo si guarda solo attorno alla linea: devono uscire gli stessi semafori che guardandoli tutti, e in fretta. */
    @Test fun semafori_di_un_viaggio_lungo() {
        val all = TrafficLights(File("src/main/assets/semafori.bin").readBytes())
        // Una linea a zigzag che passa da semafori veri di Milano, uno ogni tanto.
        val center = LL(45.4642, 9.1900)
        val path = all.near(center, 3000.0).sortedBy { it.lon }.filterIndexed { i, _ -> i % 10 == 0 }
        val near = TrafficLights.onLongRoute(path, all::near)
        assertTrue("${near.size}", near.size >= path.size / 2)
        assertEquals(TrafficLights.along(path, all.near(center, 6000.0)), near)
        val long = (0..12_000).map { LL(45.45 - it * 0.0002, 9.19 + it * 0.0002) }
        val t = System.nanoTime()
        TrafficLights.onLongRoute(long, all::near)
        val ms = (System.nanoTime() - t) / 1e6
        assertTrue("$ms ms", ms < 3000)
        println("semafori: ${near.size}; viaggio di ${(DemoRoute.length(long) / 1000).toInt()} km in ${ms.toInt()} ms")
    }

    @Test fun nome_sotto_la_distanza() {
        fun label(street: String, ref: String, toward: String, turn: Turn = Turn.EXIT_RIGHT) =
            Guidance.roadLabel(Maneuver(turn, 100.0, LL(45.0, 9.0), street, ref = ref, toward = toward))
        assertEquals("Via Padova", label("Via Padova", "", ""))
        assertEquals("Via Emilia", label("Via Emilia", "SS9", "LODI"))
        assertEquals("A7 verso Genova", label("Autostrada dei Giovi - Serravalle", "A7", "GENOVA"))
        assertEquals("A7 verso Genova", label("A7", "A7", "GENOVA"))
        assertEquals("SP30 verso Abbiategrasso", label("SP30", "SP30", "ABBIATEGRASSO"))
        assertEquals("Tangenziale Ovest", label("Tangenziale Ovest", "A50", "Genova"))
        assertEquals("Verso Binasco", label("", "", "Binasco"))
        assertEquals("Verso Ronco Scrivia", label("A7 dir. Genova - Svincolo Ronco Scrivia", "", "Ronco Scrivia"))
        // Senza cartello un nome tecnico è meglio di niente.
        assertEquals("Svincolo Ronco Scrivia", label("Svincolo Ronco Scrivia", "", ""))
        assertEquals("", label("", "", ""))
        assertEquals("", label("", "", "", Turn.ARRIVE))
    }

    /** L'auto della simulazione su un percorso vero, dalla città all'autostrada. */
    @Test fun auto_simulata_segue_il_percorso_alla_velocita_delle_strade() {
        val r = Route.parse(javaClass.getResource("/percorso-vero.json")!!.readText(), 1)!!
        val car = SimulatedCar(Fix(r.points[0], null, 0.0, 5.0, 0))
        assertEquals("ferma finché non c'è un percorso", 0.0, car.drive(1000)!!.speed, 0.0)
        car.follow(SimulatedCar.Pace(r))
        var t = 1000L
        var last = 0.0
        val tops = HashMap<Boolean, Double>()
        while (car.m < r.length && t < 3 * r.seconds * 1000) {
            t += 200
            val v = car.speed
            val f = car.drive(t)
            if (car.m < r.length) assertTrue("da $v a ${car.speed}", car.speed - v < 0.4 && v - car.speed < 0.9)
            assertTrue(car.m >= last)
            last = car.m
            if (f != null) assertTrue(Geo.distance(f.at, r.at(car.m).first) < 0.01)
            val fast = r.crossings[r.crossingAt(car.m)].motorway
            tops[fast] = maxOf(tops[fast] ?: 0.0, car.speed * 3.6)
            for (m in r.plan) if (m.turn == Turn.ROUNDABOUT && car.m - m.distanceM in 5.0..20.0) assertTrue("in rotonda a ${car.speed * 3.6}", car.speed * 3.6 < 40)
        }
        assertEquals(r.length, car.m, 0.1)
        assertEquals(0.0, car.speed, 0.0)
        assertTrue("in autostrada $tops", tops[true]!! in 110.0..130.0)
        assertTrue("sulle altre strade $tops", tops[false]!! in 60.0..90.0)
        // Un po' meno del tempo che dà il motore, che conta anche semafori e soste.
        assertTrue("${t / 1000} s contro ${r.seconds}", t / 1000.0 in r.seconds * 0.4..r.seconds)
    }

    /**
     * Il motore pubblico dà le medie di chi ci guida, soste comprese: in paese dai 14 ai 19 all'ora. Prese alla lettera l'auto simulata andava a
     * 20 all'ora fissi per interi viaggi. La risposta registrata viene dallo stesso motore con le stesse medie.
     */
    @Test fun auto_simulata_in_paese_non_va_a_passo_d_uomo() {
        val r = Route.parse(javaClass.getResource("/percorso-vero.json")!!.readText(), 1)!!
        // Le vie di paese, a cui il motore dà meno di 20 all'ora. Sotto i 9 sono strade private: lì si va piano davvero.
        val slow = r.crossings.withIndex().filter { (i, c) ->
            val end = r.crossings.getOrNull(i + 1)?.m ?: r.length
            end - c.m > 60 && (end - c.m) / c.seconds in 9 / 3.6..20 / 3.6
        }
        assertTrue("servono strade lente", slow.size >= 3)
        val pace = SimulatedCar.Pace(r)
        for ((i, c) in slow) {
            val end = r.crossings.getOrNull(i + 1)?.m ?: r.length
            val top = generateSequence(c.m) { it + 5 }.takeWhile { it < end }.maxOf { pace.at(it) } * 3.6
            assertTrue("a ${c.m.toInt()} m si va al massimo a ${top.toInt()} all'ora", top > 28)
        }
        // E mai più di un minuto di fila sotto i 23.
        val car = SimulatedCar(Fix(r.points[0], null, 0.0, 5.0, 0))
        car.follow(pace)
        var t = 0L
        var since = 0L
        while (car.m < r.length - 1 && t < 7_200_000) {
            t += 200
            car.drive(t)
            if (car.speed * 3.6 > 23) since = t
            assertTrue("da ${since / 1000} a ${t / 1000} s sempre piano", t - since < 60_000)
        }
    }

    /** Una superstrada per il motore è da circa 72 all'ora di media, una provinciale da 47: solo la prima è una strada veloce. */
    @Test fun superstrade_riconosciute_dalle_velocita_medie() {
        fun road(kmh: Double) = (0..9).map { LL(45.0 + it * 0.001, 9.0) }.let { p ->
            val step = Geo.distance(p[0], p[1])
            Route(1, p, (0..8).map { Crossing(it * step, it, 2, false, false, false, step / (kmh / 3.6)) }, emptyList())
        }
        for (v in listOf(62.0, 72.0, 105.0)) assertTrue("$v", road(v).fastAfter(2))
        for (v in listOf(15.0, 31.0, 47.0, 57.0)) assertTrue("$v", !road(v).fastAfter(2))
    }

    /**
     * Un percorso dritto, poi una manovra. [before] e [after] = le medie del motore, all'ora; [forks] = a quanti metri prima della manovra ci sono
     * altri bivi.
     */
    private fun turnAfter(type: String, modifier: String, before: Double, after: Double, vararg forks: Int): Maneuver {
        // Un incrocio ogni 50 m, la manovra è a 1500.
        val points = (0..40).map { Geo.move(45.0, 9.0, 0.0, it * 50.0).let { p -> LL(p.first, p.second) } }
        fun crossing(i: Int) = JSONObject().put("geometry_index", i).put("duration", 50 / ((if (i < 30) before else after) / 3.6)).put("bearings", JSONArray())
            .put("entry", JSONArray(List(if (i == 30 || (30 - i) * 50 in forks) 2 else 1) { true }))
        fun step(type: String, modifier: String, list: List<Int>) = JSONObject().put("name", "").put("duration", list.sumOf { crossing(it).getDouble("duration") })
            .put("maneuver", JSONObject().put("type", type).put("modifier", modifier)).put("intersections", JSONArray(list.map { crossing(it) }))
        val steps = listOf(step("depart", "", (0..29).toList()), step(type, modifier, (30..39).toList()), step("arrive", "", listOf(40)))
        val json = JSONObject().put("routes", JSONArray().put(JSONObject().put("geometry", Polyline.encode(points)).put("legs", JSONArray().put(JSONObject().put("steps", JSONArray(steps))))))
        return Route.parse(json.toString(), 1)!!.plan.first()
    }

    /** L'uscita di una superstrada finisce su una rampa lenta: conta come ci si arriva, altrimenti "esci a destra" si sente a 110 m. */
    @Test fun uscita_da_una_superstrada_annunciata_presto_anche_se_la_rampa_e_lenta() {
        assertTrue(turnAfter("off ramp", "slight right", 85.0, 30.0).fast)
        assertTrue("con un'altra uscita poco prima", turnAfter("off ramp", "slight right", 85.0, 30.0, 200).fast)
        assertFalse("da una strada lenta verso una veloce", turnAfter("on ramp", "slight right", 35.0, 85.0).fast)
    }

    /** "Gira a destra" detto a 250 metri con un'altra via in mezzo manderebbe in quella. */
    @Test fun svolta_secca_con_un_bivio_prima_non_si_annuncia_troppo_presto() {
        for (side in listOf("left", "right", "sharp left", "sharp right")) {
            assertTrue(side, turnAfter("turn", side, 85.0, 30.0).fast)
            assertTrue("$side, bivio lontano", turnAfter("turn", side, 85.0, 30.0, 500).fast)
            assertFalse("$side, bivio in mezzo", turnAfter("turn", side, 85.0, 30.0, 200).fast)
        }
    }

    /** In un viale veloce con un bivio ogni poco si evita solo il primo pezzo, come nelle altre vie; sulle strade senza bivi si va più in là. */
    @Test fun strada_chiusa_corta_nei_viali_con_tanti_bivi() {
        fun closed(every: Int, motorway: Boolean = false): Double {
            val p = (0..60).map { Geo.move(45.0, 9.0, 0.0, it * 50.0).let { q -> LL(q.first, q.second) } }
            val r = Route(1, p, (0..59).map { Crossing(it * 50.0, it, if (it % every == 0) 2 else 1, motorway, false, false, 50 / (72 / 3.6)) }, emptyList())
            return ClosedRoad.leftAt(r, 610.0)!!.points.zipWithNext().sumOf { (a, b) -> Geo.distance(a, b) }
        }
        assertEquals("viale, un bivio ogni 200 m", 200.0, closed(4), 5.0)
        assertEquals("superstrada, uno ogni 600 m", 1800.0, closed(12), 5.0)
        assertEquals("autostrada, anche con tanti svincoli", 1600.0, closed(4, true), 5.0)
    }

    @Test fun strada_chiusa_compare_da_sola_quando_si_esce_dal_percorso() {
        val o = ClosedOffer()
        var t = 0L
        fun run(s: Int, off: Boolean, route: Int, turn: Turn? = null) = (1..s * 10).map { t += 100; o.tick(off, route, turn, t); o.side }
        assertEquals("sul percorso non c'è", setOf(0), run(60, false, 1, Turn.LEFT).toSet())
        // Esce, il percorso nuovo arriva dopo 2 secondi e gira a sinistra: il tasto sta a destra, per 12 secondi.
        assertEquals(setOf(0), run(2, true, 1).toSet())
        val seen = run(20, false, 2, Turn.LEFT)
        assertEquals(1, seen[0])
        assertEquals(12.0, seen.count { it == 1 } / 10.0, 0.2)
        assertEquals(0, seen.last())
        // Senza risposta compare dopo 3 secondi, non si sposta quando la svolta si sa, e non resta per sempre.
        val alone = run(20, true, 2)
        assertEquals(3.0, alone.indexOf(-1) / 10.0, 0.2)
        assertEquals(setOf(-1), run(5, false, 3, Turn.RIGHT).toSet())
        run(10, false, 3)
        assertEquals(0, run(60, true, 3).last())
        // Rientra da solo: sparisce subito.
        run(1, false, 3)
        run(4, true, 3)
        assertTrue(o.side != 0)
        assertEquals(0, run(1, false, 3)[0])
        // Premuto: sparisce e per questa uscita non torna, nemmeno quando arriva il percorso che evita la strada.
        run(4, true, 3)
        o.taken()
        assertEquals(setOf(0), (run(2, true, 3) + run(15, false, 4, Turn.LEFT)).toSet())
        run(4, true, 4)
        assertTrue("alla prossima uscita sì", o.side != 0)
    }

    /** Chi trova chiuso ignora il percorso nuovo ed esce di nuovo: il tasto è già lì, e deve restarci fermo. */
    @Test fun strada_chiusa_resta_dov_e_se_si_esce_di_nuovo() {
        val o = ClosedOffer()
        var t = 0L
        fun run(s: Int, off: Boolean, route: Int, turn: Turn? = null) = (1..s * 10).map { t += 100; o.tick(off, route, turn, t); o.side }
        run(1, false, 1)
        run(2, true, 1)
        assertEquals(setOf(1), run(6, false, 2, Turn.LEFT).toSet())
        val again = run(2, true, 2, Turn.LEFT) + run(6, false, 3, Turn.RIGHT) + run(2, true, 3) + run(5, false, 4, Turn.RIGHT)
        assertEquals("né sparire né cambiare lato", setOf(1), again.toSet())
        // Anche se la seconda uscita era un salto del GPS, e dopo si è ancora sullo stesso percorso.
        assertEquals(setOf(1), (run(1, true, 4) + run(5, false, 4, Turn.RIGHT)).toSet())
        assertEquals("poi se ne va", 0, run(15, false, 4).last())
        // Senza risposta sparisce lo stesso dopo mezzo minuto.
        run(2, true, 4)
        run(5, false, 5)
        assertEquals(0, run(31, true, 5).last())
    }

    @Test fun auto_simulata_passa_al_percorso_nuovo_solo_se_ci_sta_sopra() {
        fun line(vararg p: LL): Route {
            var m = 0.0
            val c = p.toList().zipWithNext().mapIndexed { i, (a, b) -> Geo.distance(a, b).let { d -> Crossing(m, i, 2, false, false, false, d / 14).also { m += d } } }
            return Route(1, p.toList(), c, emptyList())
        }
        val old = line(LL(45.0, 9.0), LL(45.02, 9.0))
        val car = SimulatedCar(Fix(LL(45.0, 9.0), null, 0.0, 5.0, 0))
        car.follow(SimulatedCar.Pace(old))
        var t = 0L
        while (car.m < 500) car.drive(t.also { t += 200 })
        // Il percorso nuovo gira prima di dove è l'auto: lei va avanti su quello vecchio.
        car.follow(SimulatedCar.Pace(line(LL(45.002, 9.0), LL(45.003, 9.0), LL(45.003, 9.02))))
        assertTrue(car.m > 499)
        // Questo gira più avanti: ci passa senza saltare.
        val before = old.at(car.m).first
        val next = line(LL(45.004, 9.0), LL(45.01, 9.0), LL(45.01, 9.02))
        car.follow(SimulatedCar.Pace(next))
        assertTrue(car.m < 100)
        assertTrue(Geo.distance(before, next.at(car.m).first) < 1)
    }
}
