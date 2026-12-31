package it.minimapnav

import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Il viaggio vero: percorso, ricalcolo, "strada chiusa", gallerie e rete assente, su una città finta fatta a scacchiera. */
class NavigationTest {
    /** Vie ogni 300 metri, [N] per lato, tutte a doppio senso. Risponde come Valhalla. */
    private class Town(val tunnel: (Pair<Int, Int>, Pair<Int, Int>) -> Boolean = { _, _ -> false }) : RouteEngine {
        fun at(x: Double, y: Double) = Geo.move(45.0, 9.0, PI / 2, x * STEP).let { Geo.move(it.first, it.second, 0.0, y * STEP) }.let { LL(round(it.first), round(it.second)) }
        private fun round(v: Double) = Math.round(v * 1e6) / 1e6
        fun at(n: Pair<Int, Int>) = at(n.first.toDouble(), n.second.toDouble())
        private fun ways(n: Pair<Int, Int>) = listOf(1 to 0, 0 to 1, -1 to 0, 0 to -1).map { n.first + it.first to n.second + it.second }
            .filter { it.first in 0 until N && it.second in 0 until N }
        private fun nearest(p: LL) = (0 until N).flatMap { x -> (0 until N).map { x to it } }.minByOrNull { Geo.distance(at(it), p) }!!

        override fun route(request: RouteRequest): String {
            val asked = JSONObject(request.json())
            fun place(i: Int) = asked.getJSONArray("locations").getJSONObject(i).let { LL(it.getDouble("lat"), it.getDouble("lon")) }
            val to = nearest(place(1))
            // Si parte dall'incrocio davanti all'auto, che non può girarsi in mezzo alla via.
            val here = place(0)
            val dir = asked.getJSONArray("locations").getJSONObject(0).let { if (it.has("heading")) Math.toRadians(it.getDouble("heading")) else null }
            val from = if (dir == null || Geo.distance(at(nearest(here)), here) < 5) nearest(here) else
                (0 until N).flatMap { x -> (0 until N).map { x to it } }.filter { abs(Geo.angleDiff(Geo.bearing(here.lat, here.lon, at(it).lat, at(it).lon), dir)) < 0.3 }
                    .minByOrNull { Geo.distance(at(it), here) } ?: nearest(here)
            val weights = HashMap<Pair<LL, LL>, Double>()
            asked.optJSONArray("linear_cost_factors")?.let { a ->
                for (i in 0 until a.length()) Polyline.decode(a.getJSONObject(i).getString("shape")).zipWithNext().forEach { weights[it] = a.getJSONObject(i).getDouble("factor") }
            }
            val cost = hashMapOf(from to 0.0)
            val before = HashMap<Pair<Int, Int>, Pair<Int, Int>>()
            val open = hashSetOf(from)
            while (open.isNotEmpty()) {
                val n = open.minByOrNull { cost.getValue(it) }!!
                open.remove(n)
                for (w in ways(n)) {
                    // Da fermi si può andare ovunque, in viaggio non si torna subito indietro. Ogni svolta costa un po'.
                    val back = before[n]?.let { it == w } ?: (dir != null && abs(Geo.angleDiff(bearing(n, w), dir)) > 3)
                    if (back) continue
                    val turn = (before[n]?.let { bearing(it, n) } ?: dir)?.let { if (abs(Geo.angleDiff(bearing(n, w), it)) > 1) 20.0 else 0.0 } ?: 0.0
                    val c = cost.getValue(n) + turn + STEP * (weights[at(n) to at(w)] ?: 1.0)
                    if (c < (cost[w] ?: Double.MAX_VALUE)) {
                        cost[w] = c
                        before[w] = n
                        open.add(w)
                    }
                }
            }
            val nodes = generateSequence(to) { before[it] }.toList().reversed()
            if (nodes.size < 2) throw RouteFailure(Why.NO_ROUTE, "")
            return answer(nodes, here.takeIf { Geo.distance(it, at(from)) > 5 })
        }

        fun bearing(a: Pair<Int, Int>, b: Pair<Int, Int>) = at(a).let { p -> at(b).let { q -> Geo.bearing(p.lat, p.lon, q.lat, q.lon) } }

        /** Una indicazione per ogni via, un incrocio per ogni nodo. */
        fun answer(nodes: List<Pair<Int, Int>>, start: LL? = null): String {
            val points = listOfNotNull(start) + nodes.map { at(it) }
            val shift = if (start != null) 1 else 0
            val steps = JSONArray()
            fun step(type: String, modifier: String, name: String, crossings: List<JSONObject>) {
                steps.put(JSONObject().put("name", name).put("duration", crossings.size * 30.0)
                    .put("maneuver", JSONObject().put("type", type).put("modifier", modifier)).put("intersections", JSONArray(crossings)))
            }
            fun crossing(i: Int, ways: Int, dark: Boolean, last: Boolean) = JSONObject().put("geometry_index", i)
                .put("entry", JSONArray(List(ways) { true })).put("bearings", JSONArray(List(ways) { 0 })).put("classes", JSONArray(if (dark) listOf("tunnel") else emptyList<String>()))
                .apply { if (!last) put("duration", 30.0) }
            var list = ArrayList<JSONObject>()
            if (start != null) list.add(crossing(0, 1, false, false))
            var type = "depart"
            var modifier = "straight"
            for (i in 0 until nodes.size - 1) {
                val d = if (i == 0) 0.0 else Geo.angleDiff(bearing(nodes[i], nodes[i + 1]), bearing(nodes[i - 1], nodes[i]))
                if (abs(d) > 1) {
                    step(type, modifier, name(nodes[i - 1], nodes[i]), list)
                    list = ArrayList()
                    type = "turn"
                    modifier = if (d > 0) "right" else "left"
                }
                list.add(crossing(i + shift, 3, tunnel(nodes[i], nodes[i + 1]), false))
            }
            step(type, modifier, name(nodes[nodes.size - 2], nodes.last()), list)
            step("arrive", "", "", listOf(crossing(points.size - 1, 1, false, true)))
            return JSONObject().put("routes", JSONArray().put(JSONObject().put("geometry", Polyline.encode(points))
                .put("legs", JSONArray().put(JSONObject().put("steps", steps))))).toString()
        }

        private fun name(a: Pair<Int, Int>, b: Pair<Int, Int>) = if (a.first == b.first) "Via ${a.first}" else "Corso ${a.second}"
    }

    /** Un viaggio, un secondo alla volta, con le risposte del motore subito pronte. */
    private class Drive(val town: Town) : NavigationListener {
        var t = 1_000_000L
        val events = ArrayList<String>()
        val asked = ArrayList<Pair<Long, RouteRequest>>()
        var net = true
        /** Quanto ci mette il motore a rispondere. */
        var delayMs = 0L
        private var waiting: Pair<Int, RouteRequest>? = null
        val nav = Navigator({ id, r -> asked.add(t to r); waiting = id to r }, this)
        var trip: Trip? = null

        override fun routeReady(route: Route, why: Ask, closedAnyway: Boolean) { events.add("$why" + if (closedAnyway) " chiusa" else "") }
        override fun routeFailed(why: Why, ask: Ask) { events.add("$why") }
        override fun closedCorrected(closed: ClosedRoad) { events.add("era ${closed.name}") }
        override fun gpsLost(inTunnel: Boolean) { events.add("GPS perso") }
        override fun gpsFound() { events.add("GPS trovato") }
        override fun arrived() { events.add("ARRIVATO") }

        fun work() {
            while (true) {
                val (id, r) = waiting ?: return
                if (t < asked.last().first + delayMs) return
                waiting = null
                if (!net) nav.failed(id, Why.NO_ANSWER, t)
                else try { nav.answer(id, Route.parse(town.route(r), id)!!, t) } catch (e: RouteFailure) { nav.failed(id, e.why, t) }
            }
        }

        fun fix(p: LL, heading: Double) = Fix(p, heading, SPEED, 5.0, t)

        fun start(from: LL, heading: Double, to: LL) {
            nav.start(to, true, fix(from, heading))
            work()
        }

        /** Percorre [nodes] a 15 m/s da [fromM] metri, finché [stop] non dice basta. */
        fun drive(nodes: List<Pair<Int, Int>>, fromM: Double = 0.0, gps: (LL) -> Boolean = { true }, stop: () -> Boolean = { false }): Double {
            val line = Route.parse(town.answer(nodes), 0)!!
            var m = fromM
            while (m < line.length && !stop()) {
                m = min(line.length, m + SPEED)
                t += 1000
                val (p, h) = line.at(m)
                if (gps(p)) nav.onFix(fix(p, h))
                work()
                trip = nav.tick(t)
                work()
            }
            return m
        }

        fun uses(a: Pair<Int, Int>, b: Pair<Int, Int>) = (town.at(a) to town.at(b)) in nav.route!!.points.zipWithNext()
        val out get() = nav.follower!!.off
    }

    private val north = 0.0

    @Test
    fun followsTheWholeTripWithOneRequest() {
        val d = Drive(Town())
        d.start(d.town.at(1 to 0), north, d.town.at(4 to 5))
        val route = d.nav.route!!
        assertEquals(8 * STEP, route.length, 5.0)
        assertEquals(listOf(Turn.RIGHT, Turn.ARRIVE), route.plan.map { it.turn }.filter { it != Turn.LEFT }.distinct())
        assertEquals("ogni manovra ha la sua chiave", route.plan.size, route.plan.map { it.key }.toSet().size)
        val nodes = route.points.map { p -> (0 until N).flatMap { x -> (0 until N).map { x to it } }.first { d.town.at(it) == p } }
        d.drive(nodes)
        assertEquals(listOf("START", "ARRIVATO"), d.events)
        assertEquals(1, d.asked.size)
    }

    @Test
    fun aMissedTurnIsRecalculatedOnceAndCanGoBack() {
        val d = Drive(Town())
        d.start(d.town.at(1 to 0), north, d.town.at(1 to 5))
        // Invece di andare dritto gira a destra al secondo incrocio.
        d.drive(listOf(1 to 0, 1 to 1, 1 to 2, 2 to 2)) { d.events.size > 1 }
        assertEquals(listOf("START", "OFF_ROUTE"), d.events)
        assertFalse(d.out)
        assertTrue(d.asked.last().second.avoid.isEmpty())
    }

    @Test
    fun closedRoadIsWhereTheCarFirstLeftTheRouteEvenAfterIgnoringTwoRecalculations() {
        val d = Drive(Town())
        d.start(d.town.at(3 to 0), north, d.town.at(3 to 6))
        // Il percorso va dritto; l'auto gira a destra a (3, 2) e poi ignora tutti i ricalcoli.
        d.drive(listOf(3 to 0, 3 to 1, 3 to 2, 4 to 2, 5 to 2, 6 to 2)) { d.asked.size == 3 }
        assertEquals(3, d.asked.size)
        val c = d.nav.closeRoad(d.t)!!
        d.work()
        assertEquals("CLOSED", d.events.last())
        assertTrue(c.left)
        assertEquals(d.town.at(3 to 2), c.gate)
        assertEquals("Via 3", c.name)
        assertFalse("non passa dalla strada chiusa", d.uses(3 to 2, 3 to 3))
        assertTrue("non torna al distacco", d.town.at(3 to 2) !in d.nav.route!!.points.drop(1))
        assertTrue("arriva lo stesso", d.nav.route!!.points.last() == d.town.at(3 to 6))
    }

    @Test
    fun closedRoadPressedOnTheRouteMeansTheRoadAhead() {
        val d = Drive(Town())
        d.start(d.town.at(3 to 0), north, d.town.at(3 to 6))
        d.drive(listOf(3 to 0, 3 to 1, 3 to 2, 3 to 3)) { (d.trip?.done ?: 0.0) > 1.2 * STEP }
        val c = d.nav.closeRoad(d.t)!!
        d.work()
        assertFalse(c.left)
        assertEquals("CLOSED", d.events.last())
        // Il pezzo in cui si trova non lo può evitare: lascia la strada al primo incrocio.
        assertFalse(d.uses(3 to 2, 3 to 3))
        d.nav.undoClosed(d.t)
        d.work()
        assertTrue(d.uses(3 to 2, 3 to 3))
    }

    @Test
    fun anOldDetachmentIsForgottenOnceTheTripGoesElsewhere() {
        val d = Drive(Town())
        d.start(d.town.at(0 to 0), north, d.town.at(8 to 9))
        val first = d.nav.route!!
        val straight = first.plan.first().turn != Turn.ARRIVE && d.uses(0 to 1, 0 to 2)
        // Lascia il percorso al primo incrocio, poi segue quello nuovo per più di 3 km.
        val side = if (straight) listOf(0 to 0, 0 to 1, 1 to 1, 2 to 1) else listOf(0 to 0, 0 to 1, 0 to 2, 0 to 3)
        d.drive(side) { d.events.size > 1 }
        val nodes = d.nav.route!!.points.drop(1).map { p -> (0 until N).flatMap { x -> (0 until N).map { x to it } }.first { d.town.at(it) == p } }
        d.drive(nodes) { (d.trip?.done ?: 0.0) > Navigator.LEFT_MEMORY_M + 100 && (d.trip?.leftM ?: 0.0) > 400 && !d.out }
        val c = d.nav.closeRoad(d.t)!!
        assertFalse("vale la strada davanti", c.left)
    }

    @Test
    fun pressingTwiceWhileTheAnswerIsComingClosesTheRoadOnce() {
        val d = Drive(Town())
        d.delayMs = 3000
        d.start(d.town.at(3 to 0), north, d.town.at(3 to 6))
        d.t += 4000
        d.work()
        val path = listOf(3 to 0, 3 to 1, 3 to 2, 4 to 2, 5 to 2, 6 to 2)
        val m = d.drive(path) { d.out }
        val c = d.nav.closeRoad(d.t)!!
        val m2 = d.drive(path, m) { d.t > d.asked.last().first + 1000 }
        assertSame("è la stessa strada", c, d.nav.closeRoad(d.t))
        d.drive(path, m2) { d.events.last() == "CLOSED" && !d.out }
        assertEquals(1, d.nav.closedRoads.size)
        // Con il percorso nuovo in mano, premere ancora vuol dire la strada davanti.
        assertFalse(d.nav.closeRoad(d.t)!!.left)
    }

    @Test
    fun aWrongTurnAndThenAClosedRoadClosesBothAndUndoRemovesBoth() {
        val d = Drive(Town())
        d.start(d.town.at(3 to 0), north, d.town.at(3 to 9))
        // Sbaglia a (3, 1), segue il ricalcolo per un po', poi trova chiuso.
        d.drive(listOf(3 to 0, 3 to 1, 4 to 1)) { d.asked.size == 2 }
        val r = d.nav.route!!
        val nodes = r.points.drop(1).map { p -> (0 until N).flatMap { x -> (0 until N).map { x to it } }.first { d.town.at(it) == p } }
        // Segue il percorso nuovo fino al terzo incrocio e lì va dall'altra parte.
        val (a, b, c) = nodes.subList(1, 4)
        val side = listOf(1 to 0, 0 to 1, -1 to 0).map { b.first + it.first to b.second + it.second }.first { it != a && it != c }
        val away = side.first * 2 - b.first to side.second * 2 - b.second
        d.drive(listOf(nodes[0], a, b, side, away)) { d.asked.size == 3 }
        val said = d.nav.closeRoad(d.t)!!
        d.work()
        assertEquals("dice l'ultima, quella appena trovata chiusa", d.town.at(b), said.gate)
        assertEquals(2, d.nav.closedRoads.size)
        assertFalse(d.uses(b, c))
        assertFalse(d.uses(3 to 1, 3 to 2))
        d.nav.undoClosed(d.t)
        assertEquals(0, d.nav.closedRoads.size)
    }

    @Test
    fun pressedOnARampThatRunsAlongTheRoadClosesTheRoadLeftBehind() {
        val d = Drive(Town())
        d.start(d.town.at(3 to 0), north, d.town.at(3 to 8))
        // Gira a (3, 2) e preme prima che lo svio sia riconosciuto.
        val path = listOf(3 to 0, 3 to 1, 3 to 2, 4 to 2, 5 to 2, 6 to 2)
        val m = d.drive(path) { (d.trip?.done ?: 0.0) > 1.99 * STEP }
        val m2 = d.drive(path, m) { d.t > 1_000_000L + (2 * STEP / SPEED + 2) * 1000 }
        assertFalse(d.out)
        assertFalse(d.nav.closeRoad(d.t)!!.left)
        d.work()
        d.drive(path, m2) { d.nav.closedRoads.single().left }
        assertEquals(d.town.at(3 to 2), d.nav.closedRoads.single().gate)
        assertFalse(d.uses(3 to 2, 3 to 3))
        assertTrue("la strada è la stessa: non si ridice", d.events.none { it.startsWith("era") })
    }

    @Test
    fun correctsTheNameWhenTheClosedRoadWasTheOneLeftBehind() {
        val d = Drive(Town())
        d.start(d.town.at(3 to 0), north, d.town.at(7 to 4))
        // Il percorso a un certo punto lascia la Via 3 e gira a destra. L'auto preme appena prima, e poi tira dritto.
        val k = (1..5).last { d.uses(3 to it - 1, 3 to it) }
        d.drive((0..k + 3).map { 3 to it }) { (d.trip?.done ?: 0.0) > (k - 0.01) * STEP }.let { m ->
            assertEquals("Via 3", d.nav.closeRoad(d.t)!!.name)
            d.drive((0..k + 3).map { 3 to it }, m) { d.nav.closedRoads.single().left }
        }
        assertEquals(1, d.events.count { it == "era Corso $k" })
        assertEquals("Corso $k", d.nav.closedRoads.single().name)
    }

    @Test
    fun comingBackToTheRouteCancelsTheRetryAndForgetsTheDetachment() {
        val d = Drive(Town())
        d.start(d.town.at(3 to 0), north, d.town.at(3 to 8))
        d.net = false
        // Un'altra via parallela a 40 metri, poi di nuovo sul percorso.
        for (k in 1..40) {
            d.t += 1000
            val aside = if (k in 10..20) 40.0 / STEP else 0.0
            d.nav.onFix(d.fix(d.town.at(3 + aside, k * SPEED / STEP), 0.0))
            if (k == 18) d.work()
            if (k > 27) { d.net = true; d.nav.tick(d.t); d.work() }
        }
        assertEquals(listOf("START", "NO_ANSWER"), d.events)
        assertFalse(d.nav.closeRoad(d.t)!!.left)
    }

    @Test
    fun aNewTripDoesNotStartWithTheDirectionOfTheOldOne() {
        val d = Drive(Town())
        d.start(d.town.at(3 to 0), north, d.town.at(3 to 8))
        d.nav.stop()
        d.nav.start(d.town.at(5 to 5), true, Fix(d.town.at(3 to 0), null, 0.0, 5.0, d.t))
        assertNull(d.asked.last().second.heading)
    }

    @Test
    fun keepsMovingInATunnelWithoutGps() {
        val dark = { a: Pair<Int, Int>, b: Pair<Int, Int> -> a.first == 2 && b.first == 2 && min(a.second, b.second) in 2..3 }
        val d = Drive(Town(dark))
        d.start(d.town.at(2 to 0), north, d.town.at(2 to 6))
        assertEquals(1, d.nav.route!!.tunnels.size)
        assertEquals(2 * STEP, d.nav.route!!.tunnels[0].let { it.endInclusive - it.start }, 5.0)
        val from = d.town.at(2 to 2).lat
        val to = d.town.at(2 to 4).lat
        var worst = 0.0
        var truth = 0.0
        d.drive((0..6).map { 2 to it }, gps = { p -> truth = Geo.distance(p, d.town.at(2 to 0)); p.lat < from || p.lat > to }) {
            d.trip?.let { if (it.guessed) worst = maxOf(worst, abs(it.done - truth)) }
            false
        }
        assertEquals(listOf("START", "GPS perso", "GPS trovato", "ARRIVATO"), d.events)
        assertTrue("in galleria sbaglia di $worst m", worst < 45)
    }

    /** Fuori dalle gallerie senza GPS non si sa più niente: va detto finché dura, e non solo quando comincia. */
    @Test
    fun withoutGpsInTheOpenTheTripSaysItIsBlindUntilItReturns() {
        val d = Drive(Town { a, _ -> a.first == 2 && a.second in 4..5 })
        d.start(d.town.at(2 to 0), north, d.town.at(2 to 8))
        d.drive((0..8).map { 2 to it }) { (d.trip?.done ?: 0.0) > 1.5 * STEP }
        val m = d.trip!!.done
        assertFalse(d.nav.tick(d.t + 4_000)!!.blind)
        for (s in listOf(6, 60, 900)) d.nav.tick(d.t + s * 1000L)!!.let { assertTrue(it.blind); assertEquals(m, it.done, 1.0) }
        d.t += 901_000
        d.nav.onFix(Fix(d.town.at(2 to 2), north, SPEED, 5.0, d.t))
        assertFalse(d.nav.tick(d.t)!!.blind)
        // In galleria invece si va avanti a stima.
        d.drive((2..8).map { 2 to it }, gps = { it.lat < d.town.at(2 to 4).lat }) { (d.trip?.done ?: 0.0) > 4.8 * STEP }
        assertTrue(d.trip!!.guessed)
        assertFalse(d.trip!!.blind)
    }

    @Test
    fun aFixFromPhoneMastsInsideATunnelIsIgnored() {
        val d = Drive(Town { a, _ -> a.first == 2 && a.second in 2..3 })
        d.start(d.town.at(2 to 0), north, d.town.at(2 to 6))
        d.drive((0..6).map { 2 to it }) { (d.trip?.done ?: 0.0) > 2.3 * STEP }
        val before = d.trip!!.done
        d.t += 1000
        d.nav.onFix(Fix(d.town.at(3 to 1), null, 0.0, 80.0, d.t))
        assertEquals(before, d.nav.tick(d.t)!!.done, SPEED + 1)
        assertFalse(d.out)
    }

    @Test
    fun anExitTakenInsideATunnelIsNoticedAsSoonAsTheGpsReturns() {
        val d = Drive(Town { a, b -> a.first == 2 && b.first == 2 && a.second in 2..4 })
        d.start(d.town.at(2 to 0), north, d.town.at(2 to 7))
        val out = d.town.at(2.2, 0.0).lon
        // Dentro la galleria gira a destra a (2, 3): il GPS torna quando è già di lato.
        var back = 0L
        d.drive(listOf(2 to 0, 2 to 1, 2 to 2, 2 to 3, 3 to 3, 4 to 3), gps = { p -> (p.lat < d.town.at(2 to 2).lat || p.lon > out).also { if (it && p.lon > out && back == 0L) back = d.t } }) { "OFF_ROUTE" in d.events }
        assertTrue("ci mette ${d.t - back} ms", d.t - back <= 2000)
        val c = d.nav.closeRoad(d.t)!!
        d.work()
        assertTrue("la strada chiusa comprende quella dopo l'uscita vera", d.town.at(2 to 3) in c.points && d.town.at(2 to 4) in c.points)
        assertFalse(d.uses(2 to 3, 2 to 4))
    }

    @Test
    fun withoutNetworkKeepsTheOldLineAndAsksAgainAtLeastEveryFifteenSeconds() {
        val d = Drive(Town())
        d.start(d.town.at(1 to 0), north, d.town.at(1 to 8))
        val old = d.nav.route
        val path = listOf(1 to 0, 1 to 1, 1 to 2, 2 to 2, 3 to 2, 4 to 2, 5 to 2, 6 to 2)
        val m = d.drive(path) { (d.trip?.done ?: 0.0) > 1.5 * STEP }
        d.net = false
        d.drive(path, m)
        assertSame(old, d.nav.route)
        val times = d.asked.drop(1).map { it.first }
        assertTrue(times.size > 4)
        assertTrue("attese ${times.zipWithNext { a, b -> b - a }}", times.zipWithNext { a, b -> b - a }.all { it <= 16_000 })
        // Il tasto premuto senza rete non si perde: la richiesta parte dalla posizione che si ha quando torna.
        val c = d.nav.closeRoad(d.t)!!
        d.work()
        assertEquals(d.town.at(1 to 2), c.gate)
        d.drive(listOf(6 to 2, 6 to 3, 6 to 4)) { d.t > times.last() + 20_000 }
        d.net = true
        d.nav.retryNow(d.t)
        d.work()
        assertEquals("CLOSED", d.events.last())
        assertTrue(Geo.distance(d.asked.last().second.from, d.town.at(6 to 2)) > 100)
        assertFalse(d.uses(1 to 2, 1 to 3))
    }

    @Test
    fun saysWhenTheOnlyRoadIsTheClosedOne() {
        // Una strada sola: il motore ridà sempre la stessa.
        val only = object : NavigationListener {
            var anyway = false
            override fun routeReady(route: Route, why: Ask, closedAnyway: Boolean) { if (why == Ask.CLOSED) anyway = closedAnyway }
        }
        val town = Town()
        val same = town.answer((0..6).map { 0 to it })
        val ids = ArrayList<Pair<Int, RouteRequest>>()
        val nav = Navigator({ id, r -> ids.add(id to r) }, only)
        var t = 1_000_000L
        fun work() { var n = 0; while (ids.isNotEmpty() && n++ < 20) { val (id, r) = ids.removeAt(0); if (r.forbid.isNotEmpty()) nav.failed(id, Why.NO_ROUTE, t) else nav.answer(id, Route.parse(same, id)!!, t) } }
        nav.start(town.at(0 to 6), true, Fix(town.at(0 to 0), 0.0, 10.0, 5.0, t))
        work()
        assertNotNull(nav.route)
        // Esce di lato e poi preme il tasto.
        for (k in 1..8) { t += 1000; nav.onFix(Fix(town.at(k * 0.05, 1.0), PI / 2, 15.0, 5.0, t)) }
        work()
        t += 6000
        assertNotNull(nav.closeRoad(t))
        work()
        assertTrue(only.anyway)
    }

    @Test
    fun readsARealAnswerFromTheEngine() {
        val r = Route.parse(javaClass.getResource("/percorso-vero.json")!!.readText(), 7)!!
        val total = JSONObject(javaClass.getResource("/percorso-vero.json")!!.readText()).getJSONArray("routes").getJSONObject(0)
        assertEquals(total.getDouble("distance"), r.length, total.getDouble("distance") * 0.01)
        assertEquals(total.getDouble("duration"), r.seconds, 1.0)
        assertEquals(r.length, r.plan.last().distanceM, 1.0)
        assertTrue(r.plan.zipWithNext().all { (a, b) -> a.distanceM <= b.distanceM })
        assertTrue("c'è una rotonda con la sua uscita", r.plan.any { it.turn == Turn.ROUNDABOUT && it.exit > 0 && it.street.isNotEmpty() })
        assertTrue("c'è un'uscita con la direzione del cartello", r.plan.any { it.turn == Turn.EXIT_RIGHT && it.toward.isNotEmpty() && it.fast })
        // Alla rotonda si entra nella SP30: la A7 sul cartello è più avanti.
        r.plan.first { it.turn == Turn.ROUNDABOUT && it.toward == "ABBIATEGRASSO" }.let { assertEquals("SP30", it.ref) }
        r.plan.first { it.toward == "GENOVA" }.let { assertEquals("A7", it.ref) }
        assertTrue(r.hasTolls)
        assertEquals(7001, r.plan.first().key)
        assertNull(Route.parse("""{"code":"NoRoute"}""", 1))
    }

    @Test
    fun countsTheRoundaboutExitsInsteadOfTrustingTheEngine() {
        fun exits(json: String) = Route.parse(json, 1)!!.plan.filter { it.turn == Turn.ROUNDABOUT }.map { it.exit }
        assertEquals(listOf(3, 2), exits(javaClass.getResource("/percorso-vero.json")!!.readText()))
        // Piazzale Brescia a Milano, risposte vere in cui il numero del motore è sempre 2: prima uscita, e poi la quarta.
        val both = JSONArray(javaClass.getResource("/rotonde-vere.json")!!.readText())
        assertEquals(listOf("Via Lorenzo di Credi" to 1), Route.parse(both.getJSONObject(0).toString(), 1)!!.plan.filter { it.turn == Turn.ROUNDABOUT }.map { it.street to it.exit })
        assertTrue(Route.parse(both.getJSONObject(1).toString(), 1)!!.plan.any { it.turn == Turn.ROUNDABOUT && it.street == "Viale Murillo" && it.exit == 4 })
    }

    @Test
    fun choosesTheRoadNumberWrittenOnItalianSigns() {
        assertEquals("A7", Route.ref("E 62;A7"))
        assertEquals("SS36", Route.ref("SS36"))
        assertEquals("", Route.ref(""))
        assertEquals("SS617", Route.signRef("SS617, A1 A21: CREMONA, LODI"))
        assertEquals("A50", Route.signRef("A50 Tangenziale Ovest, ss 35: BOLOGNA"))
        assertEquals("", Route.signRef("BEREGUARDO, PAVIA nord"))
        assertEquals("GENOVA", Route.toward("A7, A50: GENOVA, Aeroporti"))
        assertEquals("", Route.toward("A51", "A51", "Tangenziale Est"))
        assertEquals("Linate", Route.toward("A 51, Linate", "A51", ""))
    }

    @Test
    fun linesSurviveBeingWrittenAsText() {
        val line = listOf(LL(45.123456, 9.654321), LL(-0.000001, -179.999999), LL(45.0, 9.0))
        for ((a, b) in line.zip(Polyline.decode(Polyline.encode(line)))) {
            assertEquals(a.lat, b.lat, 1e-9)
            assertEquals(a.lon, b.lon, 1e-9)
        }
    }

    @Test
    fun theRequestCarriesTollsDirectionAndClosedRoads() {
        val line = listOf(LL(45.0, 9.0), LL(45.01, 9.0))
        val j = JSONObject(RouteRequest(LL(45.0, 9.0), -PI / 2, LL(46.0, 9.0), false, listOf(Avoid(line, 1000.0))).json())
        assertEquals(270, j.getJSONArray("locations").getJSONObject(0).getInt("heading"))
        assertTrue(j.getJSONObject("costing_options").getJSONObject("auto").getBoolean("exclude_tolls"))
        assertEquals(Polyline.encode(line), j.getJSONArray("linear_cost_factors").getJSONObject(0).getString("shape"))
        assertFalse(j.has("exclude_locations"))
    }

    @Test
    fun tellsAnImpossibleRouteFromABusyServer() {
        fun ask(code: Int, body: String): Why {
            ServerSocket(0).use { s ->
                thread {
                    s.accept().use { c ->
                        val i = c.getInputStream().bufferedReader()
                        var length = 0
                        while (true) {
                            val l = i.readLine() ?: break
                            if (l.startsWith("Content-Length", true)) length = l.substringAfter(":").trim().toInt()
                            if (l.isEmpty()) break
                        }
                        repeat(length) { i.read() }
                        c.getOutputStream().write("HTTP/1.1 $code X\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
                    }
                }
                try {
                    OnlineEngine("http://127.0.0.1:${s.localPort}/route", 0).route(RouteRequest(LL(45.0, 9.0), null, LL(45.1, 9.0)))
                    fail("doveva fallire")
                } catch (e: RouteFailure) {
                    return e.why
                }
            }
            error("")
        }
        assertEquals(Why.NO_ROUTE, ask(400, """{"code":"NoRoute"}"""))
        assertEquals("una richiesta sbagliata lo resta", Why.NO_ROUTE, ask(400, """{"code":"DistanceExceeded"}"""))
        assertEquals(Why.NO_ANSWER, ask(429, "troppe richieste"))
        assertEquals(Why.NO_ANSWER, ask(503, ""))
    }

    private companion object {
        const val N = 10
        const val STEP = 300.0
        const val SPEED = 15.0
    }

    /** Un'uscita con tre corsie, come la dà il motore: due vanno dritte e una esce. */
    @Test fun corsie_prima_di_una_svolta() {
        fun arrow(d: String, ok: Boolean) = """{"indications":["$d"],"valid":$ok,"active":$ok${if (ok) ""","valid_indication":"$d"""" else ""}}"""
        fun json(lanes: String) = """{"code":"Ok","routes":[{"distance":300,"duration":30,"geometry":${org.json.JSONObject.quote(Polyline.encode(listOf(LL(45.0, 9.0), LL(45.001, 9.0), LL(45.002, 9.0005))))},"legs":[{"steps":[
            {"duration":10,"maneuver":{"type":"depart"},"intersections":[{"geometry_index":0,"entry":[true]}]},
            {"duration":10,"maneuver":{"type":"off ramp","modifier":"slight right"},"intersections":[{"geometry_index":1,"entry":[true,true,false]$lanes}]},
            {"duration":0,"maneuver":{"type":"arrive"},"intersections":[{"geometry_index":2,"entry":[true]}]}]}]}]}"""
        fun read(lanes: String) = Route.parse(json(lanes), 1)!!.let { r -> r.lanes(r.plan.first { it.turn == Turn.EXIT_RIGHT }) }
        val l = read(""","lanes":[${arrow("straight", false)},${arrow("straight", false)},${arrow("slight right", true)}]""")
        assertEquals(listOf(false, false, true), l.map { it.good })
        assertEquals(listOf("straight"), l[0].arrows)
        assertEquals("slight right", l[2].arrow)
        assertEquals(0, read("").size)
        assertEquals("nessuna buona: non dice niente", 0, read(""","lanes":[${arrow("straight", false)}]""").size)
    }
}
