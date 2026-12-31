package it.minimapnav

import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** Chi calcola il percorso, con e senza rete, con la mappa finta di scripts/mappa/prova_pacchi.py. */
class TripEngineTest {
    private val dir: File = Files.createTempDirectory("motore").toFile()
    private val published = File("src/test/resources/mappa-prova")
    private val genoa = LL(44.41, 8.93)
    private val near = LL(44.42, 8.94)
    /** Questo riquadro della mappa finta tocca il confine. */
    private val bari = LL(41.12, 16.87)
    private val paris = LL(48.85, 2.35)

    private val server = ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"))
    @Volatile private var asked = 0
    private var delayMs = 0L
    private var netAnswer = 200 to answer(1_000, 100)
    private var phoneAnswer = answer(1_000, 200)
    private val opened = ArrayList<File>()
    private var closed = 0

    private fun answer(m: Int, s: Int) = """{"code":"Ok","routes":[{"distance":$m,"duration":$s}],"waypoints":[]}"""

    @Before fun start() {
        thread(isDaemon = true) { try { while (true) server.accept().let { thread(isDaemon = true) { reply(it) } } } catch (e: IOException) { } }
    }

    /** Un server in rete ridotto all'osso: legge la richiesta intera, aspetta e risponde. Chi ha chiesto può essersene già andato. */
    private fun reply(s: Socket) = try {
        s.use {
            asked++
            val input = s.getInputStream().buffered()
            var length = 0
            while (true) {
                val line = generateSequence { input.read().takeIf { it >= 0 && it != '\n'.code } }.map { it.toChar() }.joinToString("").trim()
                if (line.isEmpty()) break
                if (line.startsWith("Content-Length:", true)) length = line.substringAfter(':').trim().toInt()
            }
            repeat(length) { input.read() }
            Thread.sleep(delayMs)
            val (code, text) = netAnswer
            s.getOutputStream().write("HTTP/1.1 $code X\r\nContent-Length: ${text.length}\r\nConnection: close\r\n\r\n$text".toByteArray())
        }
    } catch (e: IOException) { }

    @After fun stop() { server.close(); dir.deleteRecursively() }

    private val url get() = "http://127.0.0.1:${server.localPort}/route"
    private val nowhere = "http://127.0.0.1:1/route"

    private fun map(day: String = "20260102", until: Int = Int.MAX_VALUE) = MapData(File(dir, "mappa")) { FileShelf(it) }.also { d ->
        val source = MapSource { name, from -> from to File(published, if (name == MapIndex.NAME) "indice-$day.json" else name).inputStream() }
        try { MapUpdate(d, source, near = { genoa }, stopped = { d.arrivedZones().size >= until }).run() } catch (e: MapUpdate.Stopped) { }
    }

    private fun phone(d: MapData, app: String = "1") = PhoneEngine(d, { """{"mjolnir":{"tile_dir":""}}""" }, File(dir, "valhalla.json"), File(dir, "calcolo"), app) { f ->
        opened.add(File(org.json.JSONObject(f.readText()).getJSONObject("mjolnir").getString("tile_dir")))
        assertTrue(opened.last().isDirectory)
        object : Valhalla {
            override fun route(request: String) = phoneAnswer
            override fun close() { closed++ }
        }
    }

    private fun engine(d: MapData, url: String = this.url, wait: Long = 2_000) = TripEngine(phone(d), OnlineEngine(url, 0), { d }, wait)
    private fun trip(to: LL, vararg avoid: Avoid) = RouteRequest(genoa, null, to, avoid = avoid.toList())

    @Test fun dentroLaMappaCalcolaIlTelefono() = map().use { d ->
        val e = engine(d)
        assertEquals(phoneAnswer, e.route(trip(near)))
        assertTrue(e.fromPhone)
        assertFalse(e.outside)
        assertEquals(0, asked)
    }

    @Test fun seIlTelefonoNonTrovaSiChiedeAllaRete() = map().use { d ->
        phoneAnswer = """{"code":442,"message":"No path could be found for input"}"""
        val e = engine(d)
        assertEquals(netAnswer.second, e.route(trip(near)))
        assertFalse(e.fromPhone)
        // Senza rete si dice che la strada non c'è, non che manca internet.
        try { engine(d, nowhere).route(trip(near)); fail() } catch (f: RouteFailure) { assertEquals(Why.NO_ROUTE, f.why) }
    }

    @Test fun vicinoAlConfineVinceLaReteSeRispondeInFretta() = map().use { d ->
        assertEquals(netAnswer.second, engine(d).route(trip(bari)))
        delayMs = 3_000
        val e = engine(d, wait = 300)
        val start = System.nanoTime()
        assertEquals(phoneAnswer, e.route(trip(bari)))
        assertTrue(e.fromPhone)
        assertTrue((System.nanoTime() - start) / 1e6 < 2_000)
        assertEquals(phoneAnswer, engine(d, nowhere).route(trip(bari)))
    }

    @Test fun allEsteroServeLaRete() = map().use { d ->
        val e = engine(d)
        assertEquals(netAnswer.second, e.route(trip(paris)))
        assertTrue(e.outside)
        assertEquals(0, opened.size)
        val off = engine(d, nowhere)
        try { off.route(trip(paris)); fail() } catch (f: RouteFailure) { assertEquals(Why.NO_ANSWER, f.why) }
        assertTrue(off.outside)
    }

    @Test fun conLaMappaCominciataSoloLeZoneCheCiSono() = map(until = 2).use { d ->
        // Genova c'è, Bari no.
        assertEquals(phoneAnswer, engine(d, nowhere).route(trip(near)))
        assertEquals(netAnswer.second, engine(d).route(trip(near)))
        val off = engine(d, nowhere)
        try { off.route(trip(bari)); fail() } catch (f: RouteFailure) { assertTrue(off.outside) }
    }

    /** Quanti millisecondi aspetta il viaggio, con la ricerca della strada più veloce già partita da [after] millisecondi. */
    private fun waited(trip: TripEngine, search: TripEngine, after: Long, meanwhile: () -> Unit = {}): Long {
        val t = thread(isDaemon = true) { repeat(9) { try { search.route(trip(near)) } catch (e: RouteFailure) { } } }
        Thread.sleep(after)
        meanwhile()
        val start = System.nanoTime()
        trip.route(trip(near))
        val ms = (System.nanoTime() - start) / 1_000_000
        t.join(20_000)
        assertFalse("la ricerca finisce", t.isAlive)
        return ms
    }

    /** Il server risponde alla ricerca dopo 4 secondi, al viaggio subito. */
    @Test fun ilViaggioNonAspettaLaRicercaInRete() {
        fun run(trip: TripEngine, search: TripEngine): Long { delayMs = 4_000; return waited(trip, search, 500) { delayMs = 0 } }
        val none = { throw AssertionError() }
        val shared = OnlineEngine(url, 0)
        val old = run(TripEngine({ none() }, shared, { null }), TripEngine({ none() }, shared, { null }))
        val last = java.util.concurrent.atomic.AtomicLong()
        val trip = TripEngine({ none() }, OnlineEngine(url, 1_100, last), { null })
        val new = run(trip, TripEngine({ none() }, OnlineEngine(url, 1_500, last), { null }, first = trip))
        println("ricalcolo durante la ricerca, in rete: $old ms con un motore solo, $new ms con due")
        assertTrue("$old", old >= 3_000)
        // Al massimo il secondo che il server vuole tra due domande.
        assertTrue("$new", new < 2_000)
    }

    /** Un calcolo sul telefono non si ferma a metà, ma dopo quello tocca al viaggio, e finché calcola la ricerca non ne comincia altri. */
    @Test fun sulTelefonoIlViaggioAspettaAlMassimoUnaCandidata() = map().use { d ->
        val order = java.util.Collections.synchronizedList(ArrayList<String>())
        val e = PhoneEngine(d, { """{"mjolnir":{"tile_dir":""}}""" }, File(dir, "valhalla.json"), File(dir, "calcolo"), "1") {
            object : Valhalla {
                override fun route(request: String): String { order.add(Thread.currentThread().name); Thread.sleep(400); return phoneAnswer }
                override fun close() { }
            }
        }
        val trip = TripEngine(e, OnlineEngine(url, 0), { d })
        val search = TripEngine(e, OnlineEngine(url, 0), { d }, first = trip)
        repeat(5) { n ->
            order.clear()
            val ms = waited(trip, search, 500L + 70 * n)
            println("ricalcolo durante la ricerca, sul telefono: $ms ms, un calcolo ne dura 400; calcoli in tutto ${order.size}")
            assertTrue("$ms", ms < 2 * 400 + 200)
        }
        assertEquals("la ricerca che cede il posto non va in rete", 0, asked)
    }

    @Test fun senzaMappaTuttoComePrima() {
        val e = TripEngine({ throw AssertionError() }, OnlineEngine(url, 0), { null })
        assertEquals(netAnswer.second, e.route(trip(near)))
        assertFalse(e.outside)
    }

    @Test fun unaStradaTroppoLungaSiConfrontaConLaRete() = map("20260105").use { d ->
        // Riquadro nella mappa e lontano dal confine, a 10 km: 60 km di strada sono troppi.
        val to = LL(44.5, 8.93)
        phoneAnswer = answer(60_000, 4_000)
        netAnswer = 200 to answer(20_000, 1_500)
        assertEquals(netAnswer.second, engine(d).route(trip(to)))
        netAnswer = 200 to answer(70_000, 5_000)
        assertEquals(phoneAnswer, engine(d).route(trip(to)))
        assertEquals(2, asked)
        assertEquals(phoneAnswer, engine(d, nowhere).route(trip(to)))
        // Con una strada chiusa il giro lungo è quello che ci si aspetta.
        assertEquals(phoneAnswer, engine(d).route(trip(to, Avoid(listOf(genoa, near), 1000.0))))
        assertEquals(2, asked)
    }

    @Test fun conLaMappaNuovaSiRiapreIlMotore() = map("20260101").use { d ->
        val e = phone(d)
        e.route(trip(near)); e.route(trip(near))
        assertEquals(1, opened.size)
        MapUpdate(d, { name, from -> from to File(published, if (name == MapIndex.NAME) "indice-20260102.json" else name).inputStream() }).run()
        e.route(trip(near))
        assertEquals(2, opened.size)
        assertEquals("strade-20260102", opened.last().name)
        assertEquals(1, closed)
    }

    @Test fun dopoDueBlocchiSiUsaLaRete() = map().use { d ->
        val trace = File(dir, "calcolo")
        // L'app che muore durante il calcolo lascia il segno; la volta dopo riprova.
        trace.writeText("1\n20260102 1")
        assertEquals(phoneAnswer, engine(d).route(trip(near)))
        assertFalse(trace.exists())
        trace.writeText("1\n20260102 2")
        assertTrue(phone(d).stuck)
        assertEquals(netAnswer.second, engine(d).route(trip(near)))
        // Una versione nuova dell'app ci riprova.
        assertFalse(phone(d, "2").stuck)
        assertEquals(phoneAnswer, phone(d, "2").route(trip(near)))
    }

    /** Un motore che uccide l'app ogni volta: con una mappa nuova ogni notte l'app non deve morire ogni giorno. */
    @Test fun seMuoreConDueMappeDiverseRestaSpento() {
        val trace = File(dir, "calcolo")
        var deaths = 0
        // Quello che resta sul disco se l'app muore mentre il motore calcola.
        fun trips(d: MapData, app: String = "1") = repeat(5) {
            var left = ""
            val e = PhoneEngine(d, { """{"mjolnir":{"tile_dir":""}}""" }, File(dir, "valhalla.json"), trace, app) {
                object : Valhalla {
                    override fun route(request: String): String { left = trace.readText(); throw IllegalStateException("morta") }
                    override fun close() { }
                }
            }
            try { e.route(trip(near)); fail() } catch (x: RouteFailure) { }
            if (left.isNotEmpty()) { deaths++; trace.writeText(left) }
        }
        val d = map("20260101")
        trips(d)
        assertEquals(2, deaths)
        for (day in listOf("20260102", "20260103", "20260105")) {
            MapUpdate(d, { name, from -> from to File(published, if (name == MapIndex.NAME) "indice-$day.json" else name).inputStream() }).run()
            trips(d)
            assertEquals("con la mappa del $day", 3, deaths)
        }
        assertTrue(phone(d).stuck)
        // Con un'altra versione dell'app si riprova, e se va bene i segni spariscono.
        assertEquals(phoneAnswer, phone(d, "2").route(trip(near)))
        assertFalse(trace.exists())
        d.close()
    }
}
