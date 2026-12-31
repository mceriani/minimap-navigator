package it.minimapnav

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs

/**
 * Un viaggio intero come lo vede chi guida: percorso, posizioni, mappa e tasti dell'app da una parte, il firmware vero nello schermo simulato dall'altra, e in
 * mezzo un Bluetooth finto. La città è inventata: strade ogni [STREET_M] metri e un palazzo in ogni isolato.
 */
class DisplayTripTest {
    private val open = ArrayList<DisplayScreen>()
    @After fun close() = open.forEach { it.close() }

    private fun p(x: Double, y: Double) = Geo.move(45.5, 9.2, PI / 2, x).let { Geo.move(it.first, it.second, 0.0, y) }.let { LL(it.first, it.second) }

    private fun city(): RoadTile {
        val lines = (-10..20).flatMap { i -> listOf(listOf(p(i * STREET_M, -1200.0), p(i * STREET_M, 2400.0)), listOf(p(-1200.0, i * STREET_M), p(2400.0, i * STREET_M))) }
            .map { (a, b) -> (0..30).map { k -> LL(a.lat + (b.lat - a.lat) * k / 30, a.lon + (b.lon - a.lon) * k / 30) } }
        val houses = (-10..19).flatMap { i -> (-10..19).map { j ->
            val (x, y) = i * STREET_M + 14 to j * STREET_M + 14
            Building(listOf(listOf(p(x, y), p(x + 92, y), p(x + 92, y + 92), p(x, y + 92), p(x, y))), 12.0)
        } }
        return RoadTile(lines.map { Road(it, 0, "secondary") }, lines.mapIndexed { i, l -> NamedLine("Via $i", l) }, emptyList(), lines.map { DrawnRoad(it, RoadWidths.MAIN, false, false, false, false) },
            readBuildings = { houses })
    }

    /** Il percorso da ([x], [y]) in poi: dritto fino alla riga [turnY], poi a destra fino a [endX]. Se è già su quella riga va solo a destra. */
    private fun route(number: Int, x: Double, y: Double, turnY: Double = 960.0, endX: Double = 1200.0): Route {
        val up = turnY - y
        val corners = if (up < 5) listOf(p(x, y), p(endX, y)) else listOf(p(x, y), p(x, turnY), p(endX, turnY))
        val points = corners.zipWithNext().flatMap { (a, b) -> (0 until 20).map { k -> LL(a.lat + (b.lat - a.lat) * k / 20, a.lon + (b.lon - a.lon) * k / 20) } } + corners.last()
        val length = maxOf(up, 0.0) + endX - x
        val plan = listOfNotNull(if (up < 5) null else Maneuver(Turn.RIGHT, up, p(x, turnY), "Via dei Pini", key = number * 10), Maneuver(Turn.ARRIVE, length, corners.last(), key = number * 10 + 1))
        return Route(number, points, listOf(Crossing(0.0, 0, 1, false, false, false, length / 10)), plan)
    }

    /** [path]: dove va davvero l'auto. */
    private inner class Drive(val path: List<LL>, val bytesPerSecond: Double = 20_000.0, val lights: List<Double> = emptyList()) {
        val device = DisplayScreen(DisplayScreen.program!!).also { open.add(it) }
        var now = 1000L
        var speed = 13.0
        var gps = true
        var online = true
        var arrived = false
        var closed = 0
        var undone = 0
        var look = LOOK
        var utc: Long? = null
        var light = 0
        var queues = Queues.OFF
        var leftS: Double? = null
        var faster: FasterRoute? = null
        /** Un errore mentre si prepara un disegno. */
        var lightsFail = false
        var taken = 0
        var refused = 0
        /** Quando si tocca "Cambia" il bivio è già passato. */
        var gone = false
        var arrivals = ArrayList<Double>()
        private val later = ArrayList<Pair<Long, () -> Unit>>()
        private fun after(ms: Long, f: () -> Unit) { later.add(now + ms to f) }

        private val along = path.zipWithNext().runningFold(0.0) { m, (a, b) -> m + Geo.distance(a, b) }
        private var m = 0.0
        private var fix = Fix(path[0], 0.0, 0.0, 4.0, now)
        private var seenAt = now
        /** La strada chiusa non cambia il percorso inventato: qui conta che cosa si vede. */
        private var number = 0
        var trip: Trip? = null
        val nav: Navigator = Navigator({ id, rq -> after(1500) {
            if (online) nav.answer(id, engine(++number, rq), now) else nav.failed(id, Why.NO_ANSWER, now)
        } }, object : NavigationListener {
            override fun routeReady(route: Route, why: Ask, closedAnyway: Boolean) = display.routeReady(why, closedAnyway)
            override fun routeFailed(why: Why, ask: Ask) = display.routeFailed(why, ask)
            override fun closedNoted(closed: ClosedRoad) = display.closedNoted(closed.name)
        })

        private fun engine(number: Int, rq: RouteRequest): Route {
            val zero = p(0.0, 0.0)
            val x = Geo.distance(zero, LL(zero.lat, rq.from.lon))
            val y = Geo.distance(zero, LL(rq.from.lat, zero.lon))
            // Se si sta andando a destra si continua a destra.
            return if (rq.heading?.let { abs(it - PI / 2) < 0.5 } == true) route(number, x, y, y) else route(number, 0.0, y)
        }

        private val tiles = mapOf(TileId(0, 0) to city())
        val link: DisplayLink = DisplayLink("prova", object : DisplayLink.Listener { override fun touched(action: Int, token: Long) = display.touched(action, token) })
        var display: DisplayTrip = newDisplay()
            private set
        private fun newDisplay() = DisplayTrip(link, object : DisplayTrip.World {
            override fun want(tiles: Collection<TileId>) {}
            override fun get(tiles: Collection<TileId>) = this@Drive.tiles
            override fun raw(tile: TileId) = ByteArray(0)
            override fun lights(near: LL, meters: Double): List<LL> { check(!lightsFail) { "errore messo apposta" }; return emptyList() }
            override fun closeRoad() { closed++; after(1) { if (nav.closeRoad(now) == null) display.nothingClosed() } }
            override fun takeFaster(f: FasterRoute) { taken++; if (gone) display.fasterGone() }
            override fun refuseFaster(f: FasterRoute) { refused++ }
            override fun undoClosed() { undone++; after(1) { nav.undoClosed(now) } }
        }, { it() }, { after(300, it) })

        private var up = false
        private var turn = 0
        private val connection: DisplayConnection = DisplayConnection(object : DisplayConnection.Radio {
            private fun soon(ms: Long, f: () -> Unit) = true.also { val t = turn; after(ms) { if (t == turn) f() } }
            override fun open(soon: Boolean) = soon(400) { connection.opened(now) }
            override fun bonded() = true
            override fun bond() = false
            override fun longer() = soon(30) { connection.longer(244, now) }
            override fun find() = soon(200) { connection.found(true, now) }
            override fun listen() = soon(30) { up = true; hear(device.ask("C $now 244")); connection.listening(true, now) }
            override fun write(packet: ByteArray): DisplayConnection.Sent {
                soon((packet.size * 1000 / bytesPerSecond).toLong().coerceAtLeast(8)) { hear(device.ask("P $now ${DisplayScreen.hex(packet)}")); connection.written(now) }
                return DisplayConnection.Sent.YES
            }
            override fun close() { turn++; if (up) device.ask("D $now"); up = false }
        }, link, { now })

        private fun hear(lines: List<String>) {
            val t = turn
            for (packet in DisplayScreen.packets(lines)) after(20) { if (t == turn) connection.received(packet, now) }
        }

        /** Il collegamento cade. */
        fun fall() {
            turn++
            device.ask("D $now")
            up = false
            connection.closed(now)
        }

        /** L'app è stata chiusa e riaperta: non sa più dove mostrava l'auto. */
        fun restart() { display = newDisplay() }

        /** Va avanti [ms] e guarda ogni fotogramma: la mappa deve arrivare dappertutto fino al bordo. Prima di avere una mappa non c'è niente da guardare. */
        fun covered(ms: Int, what: String) = repeat(ms / 40) {
            run(40)
            val s = device.state()
            if (s["mappa"] == "1") assertEquals("$what, a $now ms: $s", 0.0, s.getValue("scoperto").toDouble(), 0.0)
        }

        private var finger: Pair<Int, Int>? = null
        fun tap(x: Int, y: Int) {
            finger = x to y
            run(150)
            finger = null
            run(600)
        }

        init {
            nav.start(p(1200.0, 960.0), true, fix)
            connection.start(false, now)
        }

        fun run(ms: Int, each: (Long) -> Unit = {}) = repeat(ms / 10) {
            now += 10
            later.filter { it.first <= now }.let { due -> later.removeAll(due.toSet()); due.forEach { it.second() } }
            connection.tick(now)
            if (now % 100 == 0L) {
                m = (m + speed * 0.1).coerceAtMost(along.last())
                if (now % 1000 == 0L && gps) {
                    val i = along.indexOfLast { it <= m }.coerceAtMost(path.size - 2)
                    val at = (m - along[i]) / (along[i + 1] - along[i])
                    fix = Fix(LL(path[i].lat + (path[i + 1].lat - path[i].lat) * at, path[i].lon + (path[i + 1].lon - path[i].lon) * at),
                        Geo.bearing(path[i].lat, path[i].lon, path[i + 1].lat, path[i + 1].lon), speed, 4.0, now)
                    nav.onFix(fix)
                    seenAt = now
                }
                trip = nav.tick(now)
                display.step(now, DisplayTrip.Now(look, fix, (now - fix.timeMs) / 1000.0, traveling = true, trip = trip, tripAgo = (now - seenAt) / 1000.0, lights = lights, drivenM = m, arrived = arrived, wanted = nav.wanted,
                    online = online, leftS = leftS, queues = queues, faster = faster, utcMs = utc, light = light, arrival = { arrivals.add(it); "9:26" }))
                assertNull("un disegno è andato male", display.trouble.take())
            }
            if (now % 40 == 0L) {
                hear(device.ask("T $now ${if (finger == null) 0 else 1} ${finger?.first ?: 0} ${finger?.second ?: 0}"))
                hear(device.ask("F $now"))
            }
            each(now)
        }

        /** Quanto ci mette a tornare tutto a posto: indicazione, mappa e linea del percorso di adesso, nessun avviso. */
        fun untilGood(what: String, most: Int): Int {
            var ms = 0
            while (true) {
                val s = device.state()
                if (s["avviso"] == "" && s["guida"] == "1" && s["linea"] == "1" && s["mappa"] == "1" && s["simboli-mancanti"] == "0") return ms
                assertTrue("$what: dopo $ms ms ancora $s", ms < most)
                run(100)
                ms += 100
            }
        }

        /** Quanti punti dell'immagine hanno il colore dei palazzi. */
        fun houses() = points { r, g, b -> b - r in 27..33 && b in 69..85 && abs(g - r) <= 3 }
        /** E quanti il rosso di un semaforo: la linea è rosa. */
        fun light() = points { r, g, b -> r > 200 && g < 100 && b < 100 }

        fun points(wanted: (Int, Int, Int) -> Boolean): Int {
            val b = picture()
            return (b.indices step 3).count { wanted(b[it].toInt() and 255, b[it + 1].toInt() and 255, b[it + 2].toInt() and 255) }
        }

        /** Quanto cambia la linea, al massimo, tra una riga e quella prima, davanti all'auto e con la strada dritta in su. */
        fun unevenness(): Int {
            val b = picture()
            fun at(x: Int, y: Int, c: Int) = b[(y * 720 + x) * 3 + c].toInt() and 255
            return (261..430).maxOf { y -> (345..375).maxOf { x -> (0..2).maxOf { abs(at(x, y, it) - at(x, y - 1, it)) } } }
        }

        /** 720 righe di 720 punti, tre byte l'uno. */
        fun picture(): ByteArray {
            val f = File.createTempFile("display", ".ppm")
            device.ask("I ${f.path}")
            val b = f.readBytes()
            f.delete()
            return b.copyOfRange(b.size - 720 * 720 * 3, b.size)
        }
    }

    private val straight get() = listOf(p(0.0, 0.0), p(0.0, 960.0), p(1200.0, 960.0))

    @Test fun unViaggioDallInizioAllArrivo() {
        assumeTrue(DisplayScreen.program != null)
        val d = Drive(straight)
        println("dal collegamento alla linea ${d.untilGood("inizio", 8000)} ms")
        var bad = 0
        repeat(150) {
            d.run(1000)
            val s = d.device.state()
            if (s["avviso"] != "" || s["guida"] != "1" || s["linea"] != "1") bad++
            assertEquals("la mappa non arriva al bordo: $s", 0.0, s.getValue("scoperto").toDouble(), 0.0)
        }
        assertEquals("secondi senza guida o senza linea", 0, bad)
        d.run(20_000)
        d.arrived = true
        d.run(2000)
        assertEquals("", d.device.state()["avviso"])
    }

    /** Registrato con REGISTRA è firmware/prove/svolta.tsv.gz, il viaggio della prova di velocità del display: ci vogliono la svolta e, per tutto il tempo, linea e riquadri. */
    @Test fun unaSvoltaConLaLineaSempreInVista() {
        assumeTrue(DisplayScreen.program != null)
        val d = Drive(listOf(p(0.0, 640.0), p(0.0, 960.0), p(1200.0, 960.0)))
        d.untilGood("inizio", 8000)
        repeat(350) {
            d.run(100)
            val s = d.device.state()
            assertTrue("a ${d.now} ms: $s", s["avviso"] == "" && s["guida"] == "1" && s["linea"] == "1" && s.getValue("scoperto").toDouble() == 0.0)
        }
    }

    @Test fun iPalazziNonLampeggiano() {
        assumeTrue(DisplayScreen.program != null)
        for (rate in listOf(20_000.0, 12_000.0)) {
            val d = Drive(straight, rate)
            d.run(12_000)
            var before = d.houses()
            assertTrue("si vedono i palazzi: $before", before > 40_000)
            repeat(120) {
                d.run(200)
                // A volte l'auto rallenta e poi riparte: cambia l'ingrandimento e con lui tutta la mappa.
                d.speed = if (it / 20 % 2 == 0) 13.0 else 6.0
                val n = d.houses()
                assertTrue("a ${d.now} ms, con $rate byte al secondo, da $before punti a $n", n > before / 2)
                before = n
            }
            d.device.close()
        }
    }

    /** Il semaforo prima della svolta serve proprio quando ci si arriva: resta finché l'auto non l'ha passato. */
    @Test fun ilSemaforoRestaFinoAllaSvolta() {
        assumeTrue(DisplayScreen.program != null)
        val d = Drive(straight, lights = listOf(LIGHT_M))
        d.run(12_000)
        while (d.trip!!.done < LIGHT_M - 100) d.run(100)
        while (d.trip!!.done < LIGHT_M - 14) {
            assertTrue("sparito a ${(LIGHT_M - d.trip!!.done).toInt()} metri", d.light() > 30)
            d.run(200)
        }
        d.run(6000)
        assertEquals("passato", 0, d.light())
    }

    /** La linea arriva a pezzi di 400 metri: dove si toccano non si deve vedere un nodo. */
    @Test fun laLineaNonHaNodi() {
        assumeTrue(DisplayScreen.program != null)
        val d = Drive(straight)
        d.run(12_000)
        while (d.trip!!.done < 300) d.run(100)
        while (d.trip!!.done < 400) {
            val n = d.unevenness()
            assertTrue("a ${d.trip!!.done.toInt()} metri la linea cambia di $n", n <= 4)
            d.run(500)
        }
    }

    @Test fun stradaChiusaEAnnullaDalDisplay() {
        assumeTrue(DisplayScreen.program != null)
        // A metà strada si gira a destra prima del previsto.
        val d = Drive(listOf(p(0.0, 0.0), p(0.0, 480.0), p(1200.0, 480.0)))
        d.untilGood("inizio", 8000)
        var waited = 0
        while (d.nav.wanted != Ask.OFF_ROUTE) {
            d.run(100)
            waited += 100
            assertTrue("non si accorge che è uscito", waited < 60_000)
        }
        d.run(1500)
        d.untilGood("percorso nuovo", 6000)
        // Il tasto sta a sinistra o a destra: si tocca dove si vede, e dall'altra parte non succede niente.
        d.run(1500)
        d.tap(360, 300)
        assertEquals("in mezzo alla mappa non c'è niente da toccare", 0, d.closed)
        d.tap(175, 434)
        d.tap(545, 434)
        assertEquals("un tocco vale una volta", 1, d.closed)
        assertEquals("il dito che resta lì non preme Annulla", 0, d.undone)
        d.run(1500)
        d.tap(175, 434)
        d.tap(545, 434)
        assertEquals(1, d.undone)
        assertEquals(1, d.closed)
        d.untilGood("dopo annulla", 8000)
    }

    @Test fun ilGpsPersoSiVede() {
        assumeTrue(DisplayScreen.program != null)
        val d = Drive(straight)
        d.untilGood("inizio", 8000)
        d.run(10_000)
        d.gps = false
        d.run(12_000)
        val s = d.device.state()
        assertEquals("nessuna svolta quando non si sa dov'è l'auto", "0", s["guida"])
        assertEquals("1", s["grigia"])
        d.gps = true
        println("GPS tornato: giusto in ${d.untilGood("GPS tornato", 5000)} ms")
        assertEquals("0", d.device.state()["grigia"])
    }

    /**
     * Senza segnale l'auto resta ferma e grigia, e attorno la mappa c'è tutta. Il segnale si perde in momenti diversi: in velocità, mentre si rallenta, mentre
     * l'ingrandimento cambia per la svolta. Senza segnale si prova anche tutto quello che fa ricominciare: collegamento caduto, display riacceso, app riaperta.
     */
    /** Un errore mentre si prepara un disegno: passato quello la mappa si rifà. */
    @Test fun dopoUnErroreNelDisegnoLaMappaContinua() {
        val d = Drive(listOf(p(0.0, 0.0), p(0.0, 960.0), p(1200.0, 960.0)))
        d.run(12_000)
        assertEquals("1", d.device.state()["mappa"])
        d.lightsFail = true
        var errors = 0
        repeat(2_000) { if (errors == 0) try { d.run(10) } catch (e: IllegalStateException) { errors++ } }
        assertEquals("l'errore c'è stato", 1, errors)
        d.lightsFail = false
        d.covered(30_000, "dopo l'errore")
    }

    @Test fun senzaGpsLaMappaArrivaFinoAlBordo() {
        assumeTrue(DisplayScreen.program != null)
        for ((speed, driven) in listOf(25.0 to 200.0, 13.0 to 300.0, 25.0 to 700.0, 13.0 to 850.0, 13.0 to 940.0)) {
            val what = "a $speed m/s, perso a $driven metri"
            val d = Drive(straight)
            d.speed = speed
            d.untilGood("inizio", 8000)
            while (d.trip!!.done < driven) d.run(100)
            d.gps = false
            d.covered(9000, what)
            assertEquals(what, "1", d.device.state()["grigia"])
            d.speed = 2.0
            d.covered(6000, "$what, rallentando")
            d.fall()
            d.covered(8000, "$what, ricollegato")
            d.fall()
            d.device.ask("A")
            d.covered(12_000, "$what, display riacceso")
            assertEquals("$what: riacceso, la mappa c'è", "1", d.device.state()["mappa"])
            d.restart()
            d.covered(9000, "$what, app riaperta")
            d.speed = speed
            d.gps = true
            // Intanto l'auto è andata avanti di chilometri, e la mappa di lì deve ancora arrivare via Bluetooth: ci si salta solo quando c'è.
            d.covered(6000, "$what, tornato")
            assertEquals("$what, tornato", "0", d.device.state()["grigia"])
            d.untilGood("$what, tornato", 5000)
            d.device.close()
        }
    }

    /** Lo schermo montato con le prese a sinistra, in basso o a destra: gira l'immagine, gira il tocco, e resta così anche spegnendo. */
    @Test fun loSchermoGirato() {
        assumeTrue(DisplayScreen.program != null)
        for (quarters in 1..3) {
            val d = Drive(listOf(p(0.0, 0.0), p(0.0, 480.0), p(1200.0, 480.0)))
            // Dove finisce sul pannello un punto di quello che si vede.
            fun panel(x: Int, y: Int) = when (quarters) { 1 -> 719 - y to x; 2 -> 719 - x to 719 - y; else -> y to 719 - x }
            d.untilGood("inizio", 8000)
            d.run(3000)
            assertEquals("il display dice che è nel verso del pannello", 0, d.link.status?.turn)
            d.link.turn(quarters)
            d.run(400)
            assertEquals("l'app lo sa subito", quarters, d.link.status?.turn)
            d.run(1000)
            // Nello stesso istante, girata e dritta. I nomi delle vie si rifanno due per fotogramma.
            val turned = d.picture()
            d.device.ask("G 0")
            repeat(30) { d.device.ask("F ${d.now}") }
            val straight = d.picture()
            assertTrue("cambia qualcosa", !turned.contentEquals(straight))
            var different = 0
            for (y in 0 until 720) for (x in 0 until 720) {
                // Sul bordo del cerchio mezzo pixel c'è o non c'è.
                if ((x - 359.5) * (x - 359.5) + (y - 359.5) * (y - 359.5) > 358.0 * 358) continue
                val (px, py) = panel(x, y)
                if ((0..2).any { c -> kotlin.math.abs((straight[(y * 720 + x) * 3 + c].toInt() and 255) - (turned[(py * 720 + px) * 3 + c].toInt() and 255)) > 24 }) different++
            }
            assertTrue("$quarters quarti: $different pixel diversi", different < 60)
            d.device.ask("G $quarters")

            while (d.nav.wanted != Ask.OFF_ROUTE) d.run(100)
            d.run(1500)
            d.untilGood("percorso nuovo", 6000)
            d.run(1500)
            // Gli stessi tasti di sempre, dove si vedono adesso.
            for ((x, y) in listOf(175 to 434, 545 to 434)) panel(x, y).let { (px, py) -> d.tap(px, py) }
            assertEquals("il tocco è girato con l'immagine", 1, d.closed)

            d.fall()
            d.device.ask("A")
            d.untilGood("riacceso", 10_000)
            d.run(2500)
            assertEquals("riacceso è ancora girato", quarters, d.link.status?.turn)
        }
    }

    /** Un display con un programma di prima della 0.1.4: si può solo capovolgere, e un quarto di giro non gli arriva nemmeno. */
    @Test fun unDisplayDiPrimaSiPuoSoloCapovolgere() {
        assumeTrue(DisplayScreen.program != null)
        val d = Drive(listOf(p(0.0, 0.0), p(0.0, 480.0), p(1200.0, 480.0)))
        d.device.ask("V 12")
        d.device.ask("A")
        d.untilGood("inizio", 8000)
        d.run(3000)
        assertEquals(false, d.link.display?.quarters)
        d.link.turn(1)
        d.run(400)
        assertEquals(0, d.link.status?.turn)
        d.link.turn(2)
        d.run(400)
        assertEquals(2, d.link.status?.turn)
    }

    /** Di giorno, senza segnale come in galleria, la luce non si muove. Di notte è bassa, e il cursore la corregge. */
    @Test fun laLuceSegueIlSoleENonLaGalleria() {
        assumeTrue(DisplayScreen.program != null)
        val d = Drive(straight)
        fun light() = d.device.state().getValue("luce").toInt()
        d.utc = java.time.Instant.parse("2026-07-01T11:00:00Z").toEpochMilli()
        d.untilGood("inizio", 8000)
        d.run(3000)
        assertEquals("di giorno", 100, light())
        d.gps = false
        d.run(12_000) { if (it % 200 == 0L) assertEquals("senza segnale", 100, light()) }
        d.gps = true
        d.run(5000) { if (it % 200 == 0L) assertEquals("segnale tornato", 100, light()) }
        d.utc = java.time.Instant.parse("2026-07-01T23:00:00Z").toEpochMilli()
        d.run(500)
        assertEquals("di notte", DisplayLight.NIGHT.toInt(), light())
        d.light = -DisplayLight.STEPS
        d.run(500)
        assertEquals("tutta in meno", 6, light())
        d.light = DisplayLight.STEPS
        d.run(500)
        assertEquals("tutta in più", 100, light())
    }

    private fun offer(by: String = "Strada Provinciale 123", toll: Int = 1) = FasterRoute(route(900, 0.0, 0.0), 500.0, p(1200.0, 960.0), 3000.0, 660.0, by, toll, Avoid(emptyList(), 0.0))

    /** L'ora è quella con le code che ha il telefono, e la scritta di Google c'è quando i minuti sono suoi. */
    @Test fun leCodeSiVedonoComeSulTelefono() {
        assumeTrue(DisplayScreen.program != null)
        val d = Drive(straight)
        d.untilGood("inizio", 8000)
        d.run(3000)
        fun red() = d.points { r, g, b -> r > 240 && g in 80..100 && b in 65..90 }
        assertTrue("senza traffico è l'ora del viaggio", abs(d.arrivals.last() - d.trip!!.leftS) < 1)
        assertEquals(0, red())
        for (q in Queues.entries) {
            d.queues = q
            d.leftS = 4321.0
            d.run(1200)
            assertEquals("$q", 4321.0, d.arrivals.last(), 0.0)
            assertEquals("$q", "", d.device.state()["avviso"])
            assertEquals("$q: rosso", q.red, red() > 100)
            save(d, "code-$q")
        }
        d.look = LOOK.copy(sideBars = true)
        d.queues = Queues.LATE_PART
        d.run(2500)
        assertTrue("con le barre ai lati", red() > 100)
        save(d, "code-barre")
    }

    @Test fun laStradaPiuVeloceSiTocca() {
        assumeTrue(DisplayScreen.program != null)
        val d = Drive(straight)
        d.untilGood("inizio", 8000)
        d.run(3000)
        fun groups() = d.device.state().getValue("gruppi").split(",").filter { it.isNotEmpty() }
        val before = groups()
        d.tap(500, 350)
        assertEquals("non c'è niente da toccare", 0, d.taken + d.refused)

        d.queues = Queues.LATE
        d.leftS = 3120.0
        d.faster = offer()
        d.run(2500)
        save(d, "veloce")
        assertEquals(before + "7", groups())
        d.tap(500, 350)
        assertEquals("Cambia", 1, d.taken)
        // Il viaggio non l'ha ancora saputo, ma la proposta è già sparita e un altro tocco non fa niente.
        assertEquals(before, groups())
        d.tap(500, 350)
        d.tap(200, 350)
        assertEquals(1, d.taken)
        assertEquals(0, d.refused)

        d.faster = offer("Strada Statale 35 dei Giovi e della Riviera di Levante Nuova", -1)
        d.run(2500)
        save(d, "veloce-nome-lungo")
        d.tap(200, 350)
        assertEquals("No", 1, d.refused)
        assertEquals(1, d.taken)
        assertEquals(before, groups())

        d.gone = true
        d.faster = offer("", 0)
        d.run(2500)
        save(d, "veloce-senza-nome")
        d.tap(500, 320)
        assertEquals(2, d.taken)
        save(d, "veloce-passato")

        // Scaduta: sparisce da sola.
        d.faster = offer()
        d.run(2500)
        d.faster = null
        d.run(600)
        assertEquals(before, groups().filter { it == "7" || it in before })
    }

    /** SALVA=cartella: tiene le immagini, per guardarle. */
    private fun save(d: Drive, name: String) { System.getenv("SALVA")?.let { d.device.ask("I $it/$name.ppm") } }

    @Test fun ilCollegamentoCheCadeInViaggio() {
        assumeTrue(DisplayScreen.program != null)
        val d = Drive(straight)
        d.untilGood("inizio", 8000)
        repeat(4) {
            d.run(5000)
            d.fall()
            assertTrue("rimesso a posto in ${d.untilGood("caduta $it", 6000)} ms", true)
        }
        // Il display si spegne e si riaccende: ha perso tutto.
        d.run(3000)
        d.fall()
        d.device.ask("A")
        println("display riacceso: giusto in ${d.untilGood("riacceso", 8000)} ms")
    }

    @Test fun senzaInternetSiContinuaConIlPercorsoDiPrima() {
        assumeTrue(DisplayScreen.program != null)
        val d = Drive(listOf(p(0.0, 0.0), p(0.0, 480.0), p(1200.0, 480.0)))
        d.untilGood("inizio", 8000)
        d.online = false
        d.run(50_000)
        assertTrue(d.trip!!.offRoute)
        assertEquals("la linea di prima resta", "1", d.device.state()["linea"])
        d.online = true
        d.run(20_000)
        d.untilGood("internet tornato", 6000)
        assertTrue(!d.trip!!.offRoute)
    }

    private companion object {
        const val STREET_M = 120.0
        const val LIGHT_M = 945.0
        val LOOK = DisplayTrip.Look(RadarStyle.ALL.first { it.name == "Costa sera" }, MapStyle.Detail.MED, MapStyle.Option.DEFAULT)
    }
}
