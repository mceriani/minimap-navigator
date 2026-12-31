package it.minimapnav

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Il viaggio con la mappa sul telefono e senza rete, dall'inizio alla fine: strada chiusa, pedaggi, ricalcolo, meta fuori dalla mappa. Serve un
 * Valhalla in locale con le strade di Genova e dintorni, che fa la parte di quello dentro il telefono: MOTORE_LOCALE=http://127.0.0.1:8013/route.
 * Senza, queste prove si saltano.
 */
class WithoutNetTest {
    private val local = System.getenv("MOTORE_LOCALE")
    private val dir: File = Files.createTempDirectory("senza-rete").toFile()
    private val center = LL(44.4075, 8.9340)
    private val hill = LL(44.4180, 8.9480)
    private val paris = LL(48.85, 2.35)

    /** Quella vera è spenta: ci pensa [net]. */
    private var net = false
    private var phoneAsked = 0
    private var netAsked = 0
    private lateinit var data: MapData
    private lateinit var engine: TripEngine
    private lateinit var nav: Navigator
    private val events = ArrayList<String>()
    private var now = 0L
    private var pending: Pair<Int, RouteRequest>? = null
    private val requests = ArrayList<RouteRequest>()

    @Before fun ready() {
        assumeTrue("manca MOTORE_LOCALE", local != null)
        data = MapData(File(dir, "mappa")) { FileShelf(it) }
        val published = File("src/test/resources/mappa-prova")
        MapUpdate(data, { name, from -> from to File(published, if (name == MapIndex.NAME) "indice-20260105.json" else name).inputStream() }, near = { center }).run()
        val valhalla = OnlineEngine(local!!, 0)
        engine = TripEngine({ phoneAsked++; valhalla.route(it) }, OnlineEngine("http://127.0.0.1:1/route", 0), { data }, 500)
        nav = Navigator({ id, q -> pending = id to q; requests.add(q) }, object : NavigationListener {
            override fun routeReady(route: Route, why: Ask, closedAnyway: Boolean) { events.add("$why" + if (closedAnyway) " comunque" else "") }
            override fun routeFailed(why: Why, ask: Ask) { events.add("$ask $why") }
            override fun arrived() { events.add("arrivati") }
        })
    }

    @After fun stop() { if (local != null) data.close(); dir.deleteRecursively() }

    /** Quello che fa [Journey] in un altro thread. */
    private fun reply() {
        while (true) {
            val (id, q) = pending ?: return
            pending = null
            val r = try { Route.parse(if (net) { netAsked++; OnlineEngine(local!!, 0).route(q) } else engine.route(q), id) } catch (e: RouteFailure) { nav.failed(id, e.why, now); null }
            if (r != null) nav.answer(id, r, now)
        }
    }

    private fun drive(r: Route, from: Double, meters: Double): Double {
        var m = from
        while (m < from + meters && m < r.length) {
            now += 1000; m += 10
            val (p, h) = r.at(m)
            nav.onFix(Fix(p, h, 10.0, 5.0, now))
            nav.tick(now)
            reply()
        }
        return m
    }

    private fun begin(to: LL = hill, tolls: Boolean = true) {
        nav.start(to, tolls, Fix(center, null, 0.0, 5.0, now))
        reply()
    }

    @Test fun parteEArrivaSenzaRete() {
        begin()
        val r = nav.route!!
        drive(r, 0.0, r.length + 100)
        assertEquals(listOf("START", "arrivati"), events)
        assertTrue(engine.fromPhone)
        assertEquals(1, phoneAsked)
    }

    @Test fun stradaChiusaDavantiSenzaRete() {
        begin()
        val r = nav.route!!
        drive(r, 0.0, 300.0)
        val c = nav.closeRoad(now)!!
        reply()
        assertEquals("CLOSED", events.last())
        assertTrue(engine.fromPhone)
        assertEquals(ClosedRoad.Check.GOOD, c.check(nav.route!!))
        // E il percorso nuovo si riesce a seguire fino in fondo.
        drive(nav.route!!, 0.0, nav.route!!.length + 100)
        assertEquals("arrivati", events.last())
        assertFalse(events.any { "OFF_ROUTE" in it })
    }

    @Test fun uscitaERicalcoloSenzaReteEPoiStradaChiusa() {
        begin()
        val r = nav.route!!
        val m = drive(r, 0.0, 250.0)
        // Si finisce su un'altra strada: quella che si farebbe volendo evitare questa.
        val here = r.at(m)
        val away = Route.parse(engine.route(RouteRequest(here.first, here.second, hill, avoid = listOf(Avoid(r.points, 1000.0)))), 99)!!
        val asked = requests.size
        drive(away, 0.0, 600.0)
        assertTrue("$events", "OFF_ROUTE" in events)
        assertTrue(engine.fromPhone)
        assertTrue(requests.size > asked)
        val c = nav.closeRoad(now)!!
        assertTrue("è quella lasciata, non quella davanti", c.left)
        reply()
        assertEquals("CLOSED", events.last())
        assertEquals(ClosedRoad.Check.GOOD, c.check(nav.route!!))
        // Anche i ricalcoli dopo la tengono presente, e "Annulla" la riapre.
        assertTrue(nav.request()!!.avoid.any { it.factor == 1000.0 })
        nav.undoClosed(now)
        reply()
        assertTrue(nav.request()!!.avoid.isEmpty())
    }

    @Test fun senzaPedaggiSenzaRete() {
        // Verso la val Polcevera il motore prende l'autostrada.
        begin(LL(44.5000, 8.9300))
        assertTrue(nav.route!!.hasTolls)
        nav.setTolls(false, now)
        reply()
        assertEquals("CHANGED", events.last())
        assertFalse(nav.route!!.hasTolls)
        // Con una strada chiusa restano spenti.
        nav.closeRoad(now)
        reply()
        assertEquals("CLOSED", events.last())
        assertFalse(nav.route!!.hasTolls)
        assertTrue(engine.fromPhone)
        nav.undoClosed(now)
        nav.setTolls(true, now)
        reply()
        assertTrue(nav.route!!.hasTolls)
    }

    @Test fun metaFuoriDallaMappa() {
        begin(paris)
        assertEquals(listOf("START NO_ANSWER"), events)
        assertTrue("lo schermo deve dire che serve internet", engine.outside)
        assertEquals("il telefono non ci prova nemmeno", 0, phoneAsked)
        assertNull(nav.route)
        assertEquals(Ask.START, nav.wanted)
        // Riprova da sola, Qui la rete non torna: si cambia meta, e il telefono basta.
        now += 60_000
        nav.tick(now)
        reply()
        assertEquals("START NO_ANSWER", events.last())
        nav.stop()
        begin(hill)
        assertNotNull(nav.route)
        assertFalse(engine.outside)
    }

    /** Partita con la rete, la perde: il ricalcolo passa al telefono, e la strada chiusa di prima vale ancora. */
    @Test fun laRetePartePoiSparisce() {
        net = true
        begin()
        val r = nav.route!!
        val m = drive(r, 0.0, 200.0)
        val c = nav.closeRoad(now)!!
        reply()
        assertEquals(0, phoneAsked)
        net = false
        val here = r.at(m)
        val new = nav.route!!
        val away = Route.parse(engine.route(RouteRequest(here.first, here.second, center, avoid = listOf(Avoid(new.points, 1000.0)))), 99)!!
        drive(away, 0.0, 700.0)
        assertTrue("$events", "OFF_ROUTE" in events)
        assertTrue(phoneAsked > 0)
        assertTrue(engine.fromPhone)
        assertEquals(ClosedRoad.Check.GOOD, c.check(nav.route!!))
    }
}
