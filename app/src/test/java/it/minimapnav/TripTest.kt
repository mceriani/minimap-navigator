package it.minimapnav

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** I difetti trovati da chi ha provato la 0.3 in strada: ognuno ha la sua prova, così non torna. */
class TripTest {
    /** Punto a [x] metri a est e [y] a nord di un posto qualsiasi. */
    private fun p(x: Double, y: Double) = Geo.move(45.0, 9.0, PI / 2, x).let { Geo.move(it.first, it.second, 0.0, y) }.let { LL(it.first, it.second) }
    private fun road(vararg xy: Pair<Double, Double>, oneway: Int = 0) = Road(xy.map { p(it.first, it.second) }, oneway)
    private fun off(q: LL, roads: List<Road>) = roads.minOf { r -> r.points.zipWithNext().minOf { (a, b) -> DemoRoute.project(q, a, b).second } }
    private fun worstOff(path: List<LL>, roads: List<Road>): Double {
        var worst = 0.0
        var d = 0.0
        while (d < DemoRoute.length(path)) { worst = maxOf(worst, off(DemoRoute.at(path, d).first, roads)); d += 1.0 }
        return worst
    }

    /** Rotonda di raggio 20 attorno a (0, 0), percorsa in senso antiorario, con quattro strade a doppio senso. */
    private val ring = Road((0..8).map { k -> p(20 * cos(k * PI / 4), 20 * sin(k * PI / 4)) }.let { it.dropLast(1) + it[0] }, 1)
    private val arms = listOf(road(20.0 to 0.0, 200.0 to 0.0), road(0.0 to 20.0, 0.0 to 200.0), road(-20.0 to 0.0, -200.0 to 0.0), road(0.0 to -20.0, 0.0 to -200.0))

    @Test
    fun routeStaysOnTheRoadWhereTwoStreetsMeetSlightlyApart() {
        // Una via finisce su una trasversale, e quella dopo riparte 4 metri più in là.
        val roads = listOf(road(0.0 to -200.0, 0.0 to 0.0), road(-100.0 to 0.0, 0.0 to 0.0, 4.0 to 0.0, 30.0 to 0.0), road(4.0 to 0.0, 4.0 to 200.0, 4.0 to 400.0))
        val path = DemoRoute.build(roads, p(0.0, -200.0), 0.0)
        assertEquals(p(4.0, 400.0).lat, path.last().lat, 1e-6)
        assertTrue("fuori strada di ${worstOff(path, roads)} m", worstOff(path, roads) < 0.2)
        // Lo scarto di pochi metri non è una svolta, e la mappa non dà uno strattone.
        assertEquals(listOf(Turn.ARRIVE), Guidance.plan(path, emptyList(), emptyList()).map { it.turn })
        for (d in 150..250) assertTrue(abs(DemoRoute.mapBearing(path, d.toDouble())) < 0.25)
    }

    @Test
    fun aSmallStepBetweenTwoStreetsIsSmoothedOut() {
        val path = listOf(p(0.0, 0.0), p(0.0, 100.0), p(4.0, 100.0), p(4.0, 200.0))
        val eased = DemoRoute.easeSteps(path) { false }
        val turns = eased.zipWithNext { a, b -> Geo.bearing(a.lat, a.lon, b.lat, b.lon) }.zipWithNext { a, b -> abs(Geo.angleDiff(b, a)) }
        assertTrue("spigolo di ${Math.toDegrees(turns.max())} gradi", turns.max() < Math.toRadians(10.0))
        assertTrue(worstOff(eased, listOf(Road(path))) < 2.6)
        assertEquals(path.first(), eased.first())
        assertEquals(path.last(), eased.last())
        // Una svolta vera, anche doppia, e una rotonda non si toccano.
        val turn = listOf(p(0.0, 0.0), p(0.0, 100.0), p(6.0, 100.0), p(100.0, 100.0))
        assertEquals(turn, DemoRoute.easeSteps(turn) { false })
        assertEquals(path, DemoRoute.easeSteps(path) { true })
    }

    /** Con le due metà di una strada divisa si entra e si esce sullo stesso lato: un quarto di giro, ma si va dritti. */
    @Test
    fun goingStraightThroughARoundaboutLooksStraight() {
        val a = PI / 4
        val into = road(8.0 to -200.0, 8.0 to -60.0, 20 * cos(a) to -20 * sin(a), oneway = 1)
        val out = road(20 * cos(a) to 20 * sin(a), 8.0 to 60.0, 8.0 to 200.0, oneway = 1)
        val roads = arms.filterIndexed { i, _ -> i == 2 } + ring + into + out
        val rings = Roundabouts.find(roads)
        val s = Roundabouts.shape(DemoRoute.build(roads, p(8.0, -200.0), 0.0), rings)
        assertEquals(listOf(1), s.rings.map { it.exit })
        assertEquals(0.0, s.rings[0].degrees, 20.0)
        assertEquals(-90.0, s.rings[0].others.single(), 20.0)
    }

    @Test
    fun roundaboutIsOneManeuverWithItsExit() {
        val rings = Roundabouts.find(arms + ring)
        assertEquals(1, rings.size)
        assertEquals(4, rings[0].exits.size)
        // Dal basso all'uscita in alto: la seconda, dritto.
        val straight = listOf(p(0.0, -200.0), p(0.0, -20.0)) + ring.points.subList(7, 8) + ring.points.subList(0, 3) + p(0.0, 200.0)
        val s = Roundabouts.shape(straight, rings)
        assertEquals(listOf(2), s.rings.map { it.exit })
        assertEquals(0.0, s.rings[0].degrees, 3.0)
        val plan = Guidance.plan(s.path, s.rings, listOf(NamedLine("Via Alta", arms[1].points)))
        assertEquals(listOf(Turn.ROUNDABOUT, Turn.ARRIVE), plan.map { it.turn })
        assertEquals("Via Alta", plan[0].street)
        // Da fuori conta i metri fino all'entrata, da dentro quelli fino all'uscita.
        assertEquals(80.0, Guidance.upcoming(plan, 100.0).first!!.distanceM, 1.0)
        assertEquals(plan[0].lengthM - 20, Guidance.upcoming(plan, 200.0).first!!.distanceM, 1.0)
        assertEquals(Turn.ARRIVE, Guidance.upcoming(plan, 180 + plan[0].lengthM).first!!.turn)
    }

    /**
     * La strada a destra parte un metro dopo l'entrata: ci si passa davanti, quindi conta. E due strade diverse a pochi metri
     * una dall'altra sono due uscite, anche se vanno nella stessa direzione, mentre la stessa strada arrivata in due pezzi è una sola.
     */
    @Test
    fun exitsVeryCloseToEachOtherAreAllCounted() {
        fun on(deg: Double) = p(20 * sin(Math.toRadians(deg)), 20 * cos(Math.toRadians(deg)))
        // L'anello in senso antiorario, con un punto in più dove si attacca ogni strada. Si entra dal basso (180 gradi).
        val at = listOf(180.0, 177.0, 135.0, 92.0, 80.0, 45.0, 0.0, -20.0, -45.0, -90.0, -135.0, -180.0)
        val circle = Road(at.map(::on).let { it.dropLast(1) + it[0] }, 1)
        val into = Road(listOf(p(0.0, -200.0), on(180.0)), 1)
        val right = Road(listOf(on(177.0), p(60.0, -60.0), p(200.0, -80.0)), 1)
        val east = Road(listOf(on(92.0), p(200.0, -10.0)))
        val eastAgain = Road(listOf(on(80.0), p(60.0, -2.0), p(200.0, -8.0)))
        val northEast = Road(listOf(on(80.0), p(120.0, 160.0)))
        val north = Road(listOf(on(0.0), p(0.0, 200.0)))
        val beside = Road(listOf(on(-20.0), p(-9.0, 200.0)))
        val roads = listOf(circle, into, right, east, eastAgain, northEast, north, beside)
        val rings = Roundabouts.find(roads)
        fun exitTo(end: LL, deg: Double): Int {
            val path = listOf(into.points[0]) + at.filter { it >= deg }.map(::on) + end
            return Roundabouts.shape(path, rings).rings.single().exit
        }
        assertEquals(5, rings.single().exits.size)
        assertEquals(2, exitTo(p(200.0, -10.0), 92.0))
        assertEquals(3, exitTo(p(120.0, 160.0), 80.0))
        assertEquals(4, exitTo(p(0.0, 200.0), 0.0))
        assertEquals(5, exitTo(p(-9.0, 200.0), -20.0))
    }

    /** Chi arriva da una laterale vicina all'anello non conta come uscita la strada su cui si trova già. */
    @Test
    fun theRoadYouComeFromIsNotAnExit() {
        val path = listOf(p(-100.0, -35.0), p(0.0, -35.0), p(0.0, -20.0), ring.points[7], p(20.0, 0.0), p(200.0, 0.0))
        assertEquals(1, Roundabouts.shape(path, Roundabouts.find(arms + ring)).rings.single().exit)
    }

    /** Una carreggiata che attraversa la piazza non è un'uscita dove entra nell'anello, solo dove ne esce. */
    @Test
    fun aRoadCrossingTheRingIsNotAnExitWhereItEnters() {
        val across = road(-8.0 to -200.0, -8.0 to -16.6, -8.0 to 17.0, -8.0 to 200.0, oneway = 1)
        val rings = Roundabouts.find(arms + ring + across)
        assertEquals(5, rings.single().exits.size)
        val path = listOf(p(-200.0, 0.0)) + ring.points.subList(4, 8) + p(20.0, 0.0) + p(200.0, 0.0)
        assertEquals(2, Roundabouts.shape(path, rings).rings.single().exit)
    }

    @Test
    fun insideARoundaboutTheMetresDoNotGoUpAgain() {
        val straight = listOf(p(0.0, -200.0), p(0.0, -20.0)) + ring.points.subList(7, 8) + ring.points.subList(0, 3) + p(0.0, 200.0)
        val s = Roundabouts.shape(straight, Roundabouts.find(arms + ring))
        val plan = Guidance.plan(s.path, s.rings, emptyList())
        fun shown(done: Double) = Guidance.headline(Guidance.upcoming(plan, done).first!!)
        assertEquals("80 m", shown(100.0))
        assertEquals("Ora", shown(170.0))
        for (m in 0..(plan[0].lengthM - 7).toInt()) assertEquals("2ª uscita", shown(180.5 + m))
    }

    /** Una piega di pochi gradi che torna subito com'era non fa girare la mappa; una svolta vera sì. */
    @Test
    fun theMapDoesNotSwayAtAStaggeredCrossing() {
        val sway = listOf(p(0.0, 0.0), p(0.0, 200.0), p(6.0, 218.0), p(6.0, 420.0))
        fun turned(path: List<LL>) = DemoRoute.mapBearings(path, 2.0).let { b -> Math.toDegrees(b.max() - b.min()) }
        assertTrue(turned(sway) < 2)
        assertEquals(90.0, turned(listOf(p(0.0, 0.0), p(0.0, 200.0), p(200.0, 200.0))), 1.0)
        assertEquals(30.0, turned(listOf(p(0.0, 0.0), p(0.0, 200.0), p(100.0, 373.0))), 1.0)
    }

    /** Nell'anello si piega a destra, a sinistra e di nuovo a destra: si rallenta una volta sola e si riparte uscendo. */
    @Test
    fun aRoundaboutSlowsTheCarOnlyOnce() {
        val r = 14.0
        val ring = (-60..60 step 10).map { Math.toRadians(it.toDouble()) }.map { p(r * Math.cos(it), 100 + r * Math.sin(it)) }
        val path = listOf(p(0.0, 0.0), p(0.0, 80.0)) + ring + listOf(p(0.0, 120.0), p(0.0, 260.0))
        val bends = DemoRoute.bends(path, 5.0).toList()
        assertEquals(0.0, bends.first(), 0.01)
        assertEquals(0.0, bends.last(), 0.01)
        val slow = bends.indices.filter { bends[it] > 0.4 }
        assertEquals((slow.first()..slow.last()).toList(), slow)
        // Un angolo retto conta tutto, e solo lì intorno.
        val corner = DemoRoute.bends(listOf(p(0.0, 0.0), p(0.0, 100.0), p(100.0, 100.0)), 5.0)
        assertEquals(1.0, corner.max(), 0.01)
        assertEquals(0.0, corner[(100 - 40) / 5], 0.01)
        assertEquals(0.0, corner[(100 + 20) / 5], 0.01)
    }

    @Test
    fun longStreetNamesKeepTheSurname() {
        assertEquals(listOf("Via Monsignor Giovanni Battista Montini", "Via Mons. Giovanni Battista Montini", "Via Mons. G. B. Montini", "Via Montini"),
            StreetNames.shorter("Via Monsignor Giovanni Battista Montini"))
        assertEquals(listOf("2ª uscita · V.le G. P. da Palestrina", "2ª uscita · V.le Palestrina"), StreetNames.shorter("2ª uscita · Viale Giovanni Pierluigi da Palestrina").takeLast(2))
        assertEquals("C.so V. Emanuele II", StreetNames.shorter("Corso Vittorio Emanuele II").last())
        assertEquals("2ª uscita · Via Cavour", StreetNames.shorter("2ª uscita · Via Camillo Benso conte di Cavour").last())
        assertEquals("2ª uscita · Via F.lli Cervi", StreetNames.shorter("2ª uscita · Via Fratelli Cervi e Martiri della Libertà").last())
        assertEquals("P.za Dalla Chiesa", StreetNames.shorter("Piazza Generale Carlo Alberto Dalla Chiesa").last())
        assertEquals("Via Melzi d'Eril", StreetNames.shorter("Via Francesco Melzi d'Eril").last())
        assertEquals("P.za de Biasio", StreetNames.shorter("Piazza Don Bruno de Biasio").last())
        assertEquals("Via de la Barca", StreetNames.shorter("Via Pietro Calderon de la Barca").last())
        assertEquals("Via della Torre", StreetNames.shorter("Via Don Francesco Beniamino della Torre").last())
        assertEquals("Via Cuore Immacolato di Maria", StreetNames.shorter("Via Cuore Immacolato di Maria").last())
        assertEquals("P.za Papa Giovanni XXIII", StreetNames.shorter("Piazza Papa Giovanni Ventitreesimo").last())
        assertEquals("su Via Cavour", StreetNames.shorter("su Via Camillo Benso conte di Cavour").last())
        assertEquals("Via Quarto", StreetNames.shorter("Via Quarto").last())
        assertEquals("L.go Mozart", StreetNames.shorter("Largo Wolfgang Amadeus Mozart").last())
        assertEquals("Via Sommacampagna", StreetNames.shorter("Via privata Sommacampagna").last())
        assertEquals("Via Martiri di Cefalonia", StreetNames.shorter("Via Martiri di Cefalonia e Corfù").last())
        assertEquals("Via G. e L. Rossi", StreetNames.shorter("Via Giuseppe e Luigi Rossi").last())
        assertEquals("2ª uscita · P.za S. Giovanni Bosco", StreetNames.shorter("2ª uscita · Piazza San Giovanni Bosco").last())
        assertEquals("Via V. Emanuele II", StreetNames.shorter("Via Vittorio Emanuele Secondo").last())
        assertEquals(listOf("Via Primo Levi"), StreetNames.shorter("Via Primo Levi"))
        assertEquals("Via Papa G. Paolo II", StreetNames.shorter("Via Papa Giovanni Paolo Secondo").last())
        assertEquals("P.le Papa Giovanni XXIII", StreetNames.shorter("Piazzale Papa Giovanni XXIII").last())
        assertEquals("SP ex SS 35 dei Giovi", StreetNames.shorter("Strada Provinciale ex Strada Statale 35 dei Giovi").last())
        assertEquals("Via S. Giovanni Battista", StreetNames.shorter("Via San Giovanni Battista").last())
        for (same in listOf("Via Dante", "Via Sant'Antonio Maria Zaccaria", "Arrivo a destinazione"))
            assertEquals(listOf(same), StreetNames.shorter(same))
    }

    @Test
    fun atTheArrivalTheMetresCountDownToTheEnd() {
        fun shown(m: Double) = Guidance.headline(Maneuver(Turn.ARRIVE, m, p(0.0, 0.0)))
        assertEquals(listOf("20 m", "10 m", "Arrivato!"), listOf(18.0, 9.0, 3.0).map(::shown))
        assertEquals("12,4 km", Guidance.distanceLabel(12_400.0))
        assertEquals("1.204 km", Guidance.distanceLabel(1_204_000.0))
    }

    /** Un pezzo solo che fa un tratto di anello e poi esce: il tratto sull'anello va comunque percorso nel verso giusto. */
    @Test
    fun aRoadThatRunsAlongTheRingIsOneWayThere() {
        val half = Road(ring.points.subList(0, 5) + p(-200.0, 0.0))
        val rest = Road(ring.points.subList(4, 9))
        val roads = Roundabouts.direct(listOf(arms[0], arms[1], arms[3], half, rest)).roads
        fun near(r: Road) = r.points.all { Geo.distance(it.lat, it.lon, 45.0, 9.0) < 21 }
        assertTrue(roads.filter(::near).all { it.oneway == 1 })
        assertEquals(0, roads.single { r -> r.points.any { it == half.points.last() } }.oneway)
    }

    @Test
    fun routeIsRoundInsideARoundabout() {
        val path = listOf(p(0.0, -200.0), p(0.0, -20.0)) + ring.points.subList(7, 8) + ring.points.subList(0, 3) + p(0.0, 200.0)
        val s = Roundabouts.shape(path, Roundabouts.find(arms + ring))
        val inside = s.path.filter { Geo.distance(it.lat, it.lon, 45.0, 9.0) < 25 }
        // Nei dati ogni tratto gira di 45 gradi di colpo; sulla linea disegnata mai più di 15.
        val turns = inside.zipWithNext { a, b -> Geo.bearing(a.lat, a.lon, b.lat, b.lon) }.zipWithNext { a, b -> abs(Geo.angleDiff(b, a)) }
        assertTrue("spigolo di ${Math.toDegrees(turns.max())} gradi", turns.max() < Math.toRadians(15.0))
        for (q in inside) assertEquals(20.0, Geo.distance(q.lat, q.lon, 45.0, 9.0), 1.6)
    }

    /** In provincia quasi tutte le rotonde nei dati sono a doppio senso: senza questo sarebbero due svolte, anche contromano. */
    @Test
    fun roundaboutWithoutItsDirectionIsStillARoundabout() {
        val roads = Roundabouts.direct(arms + Road(ring.points)).roads
        assertEquals(1, Roundabouts.find(roads).size)
        val onRing = roads.filter { r -> r.points.all { Geo.distance(it.lat, it.lon, 45.0, 9.0) < 21 } }
        assertTrue(onRing.size > 1 && onRing.all { it.oneway == 1 })
        // Disegnata al contrario si gira comunque a sinistra; un isolato quadrato a doppio senso resta com'è.
        val back = Roundabouts.direct(arms + Road(ring.points.reversed())).roads.filter { r -> r.points.all { Geo.distance(it.lat, it.lon, 45.0, 9.0) < 21 } }
        assertTrue(back.all { it.oneway == -1 })
        assertTrue(Roundabouts.direct(listOf(road(0.0 to 0.0, 60.0 to 0.0, 60.0 to 60.0, 0.0 to 60.0, 0.0 to 0.0))).roads.all { it.oneway == 0 })
    }

    @Test
    fun aBlockOfOneWayStreetsIsNotARoundabout() {
        assertTrue(Roundabouts.find(listOf(road(0.0 to 0.0, 60.0 to 0.0, 60.0 to 60.0, 0.0 to 60.0, 0.0 to 0.0, oneway = 1))).isEmpty())
        // In senso orario in Italia non si gira.
        assertTrue(Roundabouts.find(listOf(Road(ring.points, -1))).isEmpty())
    }

    @Test
    fun streetWithoutANameLeavesNoName() {
        val path = listOf(p(0.0, 0.0), p(0.0, 300.0), p(300.0, 300.0))
        assertEquals("", Guidance.plan(path, emptyList(), emptyList())[0].street)
        assertEquals("SS33", Guidance.plan(path, emptyList(), listOf(NamedLine("SS33", listOf(p(-50.0, 300.0), p(300.0, 300.0)))))[0].street)
    }

    @Test
    fun aBendOfTheSameStreetIsNotATurn() {
        val bend = road(0.0 to 0.0, 0.0 to 200.0, 200.0 to 200.0)
        val path = DemoRoute.cut(bend.points, 390.0)
        fun turns(names: List<NamedLine>, vararg roads: Road) = Guidance.plan(path, emptyList(), names, roads = roads.toList()).map { it.turn }
        val name = listOf(NamedLine("Via Lunga", bend.points))
        assertEquals(listOf(Turn.ARRIVE), turns(name, bend))
        // Con un'altra strada davanti, con un nome che cambia o senza sapere che strade ci sono, l'indicazione resta.
        assertEquals(listOf(Turn.RIGHT, Turn.ARRIVE), turns(name, bend, road(0.0 to 200.0, 0.0 to 400.0)))
        assertEquals(listOf(Turn.RIGHT, Turn.ARRIVE), turns(listOf(NamedLine("Via Lunga", bend.points.take(2)), NamedLine("Via Corta", bend.points.drop(1))), bend))
        assertEquals(listOf(Turn.RIGHT, Turn.ARRIVE), turns(name))
    }

    @Test
    fun arrowsKeepAwayFromCurvesAndFromRoadsThatTouch() {
        // Metà dell'isolato corre a 5 metri da un'altra strada: la freccia va nell'altra metà.
        val a = OneWayArrows.place(listOf(road(0.0 to 0.0, 200.0 to 0.0, oneway = 1), road(-50.0 to 5.0, 120.0 to 5.0)))
        assertEquals(1, a.size)
        assertTrue(Geo.distance(a[0].at.lat, a[0].at.lon, p(0.0, 0.0).lat, p(0.0, 0.0).lon) > 125)
        // Tutto affiancato: meglio nessuna freccia che una fuori centro.
        assertTrue(OneWayArrows.place(listOf(road(0.0 to 0.0, 100.0 to 0.0, oneway = 1), road(-50.0 to 5.0, 150.0 to 5.0))).isEmpty())
        // Una curva proprio a metà.
        val bend = OneWayArrows.place(listOf(road(0.0 to 0.0, 60.0 to 0.0, 60.0 to 60.0, oneway = 1)))
        assertEquals(1, bend.size)
        assertTrue(Geo.distance(bend[0].at.lat, bend[0].at.lon, p(60.0, 0.0).lat, p(60.0, 0.0).lon) >= 5.5)
    }

    @Test
    fun onlyMainStreetsHaveTheirNameAndItNeverTurnsWithTheMap() {
        for (s in RadarStyle.ALL) {
            val layers = JSONObject(MapStyle.build(s)).getJSONArray("layers").let { l -> (0 until l.length()).map { l.getJSONObject(it) } }
            val names = layers.first { it.getString("id") == "scritte-vie" }
            assertEquals("""["in",["get","class"],["literal",["motorway","trunk","primary","secondary","tertiary"]]]""", names.getJSONArray("filter").toString())
            assertEquals("viewport", names.getJSONObject("layout").getString("text-rotation-alignment"))
            // Il posto del percorso è già preso quando si mettono nomi e simboli: chi è più in alto sceglie per primo.
            val ids = layers.map { it.getString("id") }
            for (id in listOf("scritte-vie", "poi-parking", "poi-fuel")) {
                assertTrue(ids.indexOf(id) < ids.indexOf("tieni-libero"))
                assertTrue(!layers[ids.indexOf(id)].getJSONObject("layout").has("icon-allow-overlap"))
            }
        }
    }

    /** Un parcheggio per zona, sempre gli stessi mentre l'auto va avanti, e nessuno dipende da dove passa il percorso. */
    @Test
    fun oneParkingPerArea() {
        val rnd = java.util.Random(5)
        val all = List(400) { Parking(LL(45.55 + rnd.nextDouble() * 0.01, 9.07 + rnd.nextDouble() * 0.014), 1 + rnd.nextInt(90)) }
        for (z in listOf(14.0, 15.5, 16.2)) {
            val shown = Parkings.pick(all, Parkings.step(z))
            val room = 200 * Geo.metersPerDp(Parkings.step(z), 45.55)
            assertTrue("$z: ${shown.size}", shown.isNotEmpty() && shown.size < all.size / 2)
            for ((i, a) in shown.withIndex()) for (b in shown.drop(i + 1))
                assertTrue(Geo.distance(a.at.lat, a.at.lon, b.at.lat, b.at.lon) > room * 0.7)
            // Con altri parcheggi lontani e in un altro ordine la scelta qui non cambia.
            val more = (all + List(50) { Parking(LL(45.60, 9.0 + it * 0.001), 1) }).shuffled(rnd)
            assertEquals(shown.map { it.at }.toSet(), Parkings.pick(more, Parkings.step(z + 0.2)).map { it.at }.filter { it.lat < 45.59 }.toSet())
        }
        assertEquals(emptyList<Parking>(), Parkings.pick(emptyList(), 16.0))
        // Quando lo zoom cambia, quelli già sullo schermo non si scambiano con i vicini.
        val near = Parkings.pick(all, 16.0).map { it.at }.toSet()
        val far = Parkings.pick(all, 15.5, near).map { it.at }.toSet()
        assertTrue("${far.count { it in near }} su ${far.size}", far.count { it in near } >= far.size * 0.9)
        assertEquals(far, Parkings.pick(all, 15.5, far).map { it.at }.toSet())
        // Uno zoom che oscilla sul confine tra due livelli non fa scegliere da capo.
        assertEquals(listOf(16.0, 16.0, 15.5, 15.5, 16.0), listOf(16.2, 15.95, 15.85, 16.05, 16.15).runningFold(0.0) { b, z -> Parkings.step(z, b) }.drop(1))
    }

    private val italy by lazy {
        TrafficLights(listOf("src/main/assets/semafori.bin", "app/src/main/assets/semafori.bin").map(::File).first { it.exists() }.readBytes())
    }

    @Test
    fun trafficLightsOfItalyAreInTheApp() {
        assertTrue("${italy.size} semafori", italy.size > 20_000)
        val milan = LL(45.4642, 9.19)
        val near = italy.near(milan, 1500.0)
        assertTrue("${near.size} in centro a Milano", near.size > 50)
        assertTrue(near.all { Geo.distance(it.lat, it.lon, milan.lat, milan.lon) <= 1500 })
        // Il centro di Palermo e il mare aperto.
        assertTrue(italy.near(LL(38.1157, 13.3615), 2000.0).isNotEmpty())
        assertTrue(italy.near(LL(40.0, 12.0), 5000.0).isEmpty())
    }

    /** Il semaforo sul percorso si spegne prima di toccare una scritta o il bordo della mappa rotonda, e non lampeggia. */
    @Test
    fun routeLightFadesNearLabelsAndBorder() {
        val car = LL(45.48, 9.2)
        val box = listOf(floatArrayOf(-60f, -150f, 60f, -120f))
        fun seen(x: Double, y: Double, areas: List<FloatArray> = box, border: FloatArray? = floatArrayOf(0f, -75f, 192f)): Double {
            val at = LL(car.lat - y / 111_320, car.lon + x / (111_320 * Math.cos(Math.toRadians(car.lat))))
            return TrafficLights.visibility(LightIcon(at, true), car, 0.0, 1.0, areas, border)
        }
        assertEquals(1.0, seen(20.0, -80.0), 0.0)
        assertEquals("a 3 dp dalla scritta", 0.0, seen(20.0, -99.5), 0.0)
        assertTrue("a 8 dp si sta spegnendo", seen(20.0, -94.5) in 0.3..0.7)
        assertEquals("di fianco alla scritta", 1.0, seen(82.0, -135.0), 0.0)
        assertEquals("tagliato dal bordo", 0.0, seen(185.0, -75.0), 0.0)
        assertEquals("sul telefono il cerchio non c'è", 1.0, seen(185.0, -75.0, border = null), 0.0)
    }

    @Test
    fun lightsAreCountedOncePerCrossing() {
        val path = listOf(p(0.0, 0.0), p(0.0, 600.0), p(300.0, 600.0))
        // Primo incrocio con due punti (uno per verso), uno su una via accanto, e quello della svolta.
        val on = TrafficLights.along(path, listOf(p(0.0, 185.0), p(1.0, 215.0), p(30.0, 400.0), p(0.0, 590.0)))
        assertEquals(2, on.size)
        assertEquals(2, TrafficLights.countTo(on, 0.0, 600.0))
        assertEquals(1, TrafficLights.countTo(on, 250.0, 600.0))
        // Una svolta lontana dai semafori non è "al semaforo".
        assertEquals(0, TrafficLights.countTo(on, 0.0, 400.0))
        // L'icona di quello sul percorso sta di fianco alla linea, non sopra; l'altro è più piccolo e uno solo.
        val icons = TrafficLights.icons(listOf(p(0.0, 185.0), p(30.0, 400.0), p(35.0, 405.0)), path, on, 9.0)
        assertEquals(2, icons.count { it.onRoute })
        assertEquals(1, icons.count { !it.onRoute })
        for (i in icons.filter { it.onRoute }) assertEquals(9.0, off(i.at, listOf(Road(path))), 0.2)
    }

    @Test
    fun invisibleIconsCoverTheWholeLabel() {
        val o = MapStyle.hudOffsets(-50f, 10f, 50f, 40f)
        val half = MapStyle.EMPTY_DP / 2f
        for (x in -50..50) for (y in 10..40) assertTrue(o.any { abs(it.first - x) <= half && abs(it.second - y) <= half })
        // Quelle distanziate del telefono: un simbolo largo 20 dp che tocca il rettangolo per più di 2 dp ne incontra sempre una.
        val c = MapStyle.coarseOffsets(-160f, 0f, 160f, 83f)
        assertTrue("${c.size}", c.size < 45)
        for (x in -168..168 step 2) for (y in -8..91) assertTrue("$x $y", c.any { abs(it.first - x) <= half + 10 && abs(it.second - y) <= half + 10 })
    }

    /** La fine di una via e quella che incrocia non coincidono al centimetro: il percorso non deve andare oltre e tornare. */
    @Test
    fun routeDoesNotOvershootTheCrossing() {
        fun near(want: LL, got: LL) = assertEquals(0.0, Geo.distance(want.lat, want.lon, got.lat, got.lon), 0.05)
        // Svolta a destra: la via finisce 0,9 m oltre il centro di quella che incrocia.
        val right = DemoRoute.trimSpikes(listOf(p(0.0, 0.0), p(0.0, 100.9), p(0.0, 100.0), p(80.0, 100.0))) { false }
        assertEquals(3, right.size)
        near(p(0.0, 100.0), right[1])
        // Svolta di traverso: resta il punto in cui le due vie si incrociano, non quello più vicino.
        val slanted = DemoRoute.trimSpikes(listOf(p(0.0, 0.0), p(0.0, 101.0), p(0.5, 100.5), p(80.0, 180.0))) { false }
        assertEquals(3, slanted.size)
        near(p(0.0, 100.0), slanted[1])
        // La stessa via in due riquadri che si sovrappongono: si torna indietro e si riparte.
        assertEquals(3, DemoRoute.trimSpikes(listOf(p(0.0, 0.0), p(0.0, 106.0), p(0.2, 100.0), p(0.2, 200.0))) { false }.size)
        // Una svolta normale e l'ingresso in una rotonda restano come sono.
        val plain = listOf(p(0.0, 0.0), p(0.0, 100.0), p(80.0, 100.0))
        assertEquals(plain, DemoRoute.trimSpikes(plain) { false })
        val ring = listOf(p(0.0, 0.0), p(0.0, 100.9), p(0.0, 100.0), p(80.0, 100.0))
        assertEquals(ring, DemoRoute.trimSpikes(ring) { it == ring[1] })
    }

    /** Due passaggi dallo stesso incrocio da vie diverse: ognuno dei due semafori si spegne per conto suo. */
    @Test
    fun twoPassesOfTheSameLightFadeApart() {
        val path = listOf(p(0.0, 0.0), p(0.0, 200.0), p(100.0, 200.0), p(100.0, 100.0), p(-100.0, 100.0))
        val keys = TrafficLights.icons(emptyList(), path, listOf(100.0, 500.0), 9.0).map { p(0.0, 100.0) to it.way }
        assertEquals(2, keys.toSet().size)
        val fade = LabelFade(1.0)
        fade.step(keys, listOf(1.0, 1.0), 0.1)
        assertEquals(listOf(0.0, 1.0), fade.step(keys, listOf(0.0, 1.0), 1.0))
    }

    // Un riquadro scritto a mano nel formato delle mappe vettoriali.
    private fun varint(v: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var x = v
        while (x ushr 7 != 0L) { out.write((x and 0x7f or 0x80).toInt()); x = x ushr 7 }
        out.write(x.toInt())
        return out.toByteArray()
    }
    private fun number(field: Int, v: Long) = varint(field * 8L) + varint(v)
    private fun message(field: Int, body: ByteArray) = varint(field * 8L + 2) + varint(body.size.toLong()) + body
    private fun line(vararg xy: Pair<Int, Int>): ByteArray {
        fun step(v: Int) = varint(((v shl 1) xor (v shr 31)).toLong() and 0xffffffffL)
        var out = varint(9)
        var before = 0 to 0
        for ((i, q) in xy.withIndex()) {
            if (i == 1) out += varint(((xy.size - 1) shl 3 or 2).toLong())
            out += step(q.first - before.first) + step(q.second - before.second)
            before = q
        }
        return out
    }
    private fun handmadeTile(roadAt: Int): ByteArray {
        val road = message(2, message(2, varint(0) + varint(0) + varint(1) + varint(1)) + number(3, 2) + message(4, line(0 to roadAt, 4096 to roadAt)))
        val path = message(2, message(2, varint(0) + varint(2)) + number(3, 2) + message(4, line(0 to 5, 9 to 5)))
        val roads = number(15, 2) + message(1, "transportation".toByteArray()) + road + path +
            message(3, "class".toByteArray()) + message(3, "oneway".toByteArray()) +
            message(4, message(1, "minor".toByteArray())) + message(4, number(4, -1)) + message(4, message(1, "path".toByteArray())) + number(5, 4096)
        val names = number(15, 2) + message(1, "transportation_name".toByteArray()) +
            message(2, message(2, varint(0) + varint(0)) + number(3, 2) + message(4, line(0 to roadAt, 4096 to roadAt))) +
            message(3, "name".toByteArray()) + message(4, message(1, "Via Città".toByteArray()))
        val poi = number(15, 2) + message(1, "poi".toByteArray()) +
            message(2, message(2, varint(0) + varint(0) + varint(1) + varint(1)) + number(3, 1) + message(4, line(2048 to 2048))) +
            message(3, "class".toByteArray()) + message(3, "rank".toByteArray()) +
            message(4, message(1, "parking".toByteArray())) + message(4, number(4, 7))
        return message(3, roads) + message(3, names) + message(3, poi)
    }

    @Test
    fun roadTileIsReadFromTheMapFormat() {
        val t = RoadTile.read(handmadeTile(1000), 8611, 5862)
        assertEquals("solo le strade su cui si può passare", 1, t.roads.size)
        assertEquals(-1, t.roads[0].oneway)
        assertEquals("minor", t.roads[0].cls)
        assertEquals("Via Città", t.names.single().name)
        assertEquals(7, t.parkings.single().rank)
        assertEquals(setOf(8611 to 5862), Geo.tilesAround(t.parkings.single().at, 0.0))
        // La strada che continua nel riquadro accanto si aggancia esattamente.
        assertEquals(t.roads[0].points.last(), RoadTile.read(handmadeTile(1000), 8612, 5862).roads[0].points.first())
        // Anche compresso, come arriva dalla rete.
        val zip = java.io.ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(zip).use { it.write(handmadeTile(1000)) }
        assertEquals(1, RoadTile.read(zip.toByteArray(), 8611, 5862).roads.size)
    }

    @Test
    fun nearTilesAreKeptAndRetried() {
        val dir = java.nio.file.Files.createTempDirectory("riquadri").toFile()
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        var online = true
        val fetch = { url: String ->
            asked.add(url)
            when {
                !online -> throw java.io.IOException("senza rete")
                url == "mappa" -> 200 to """{"tiles":["dati-1/{z}/{x}/{y}"]}""".toByteArray()
                url.endsWith("/3/4") -> 500 to ByteArray(0)
                else -> 200 to handmadeTile(1000)
            }
        }
        fun waitFor(what: () -> Boolean) { for (i in 0 until 200) if (what()) return else Thread.sleep(10); fail("tempo scaduto") }
        val a = 1 to 2
        val broken = 3 to 4
        val near = NearTiles(dir, "mappa", fetch)
        assertFalse(near.ready(listOf(a)))
        near.want(listOf(a))
        waitFor { near.ready(listOf(a)) }
        // Dopo, non insieme: se il riquadro rotto arrivasse per primo, la pausa chiesta dal server fermerebbe anche quello buono.
        near.want(listOf(a, broken))
        waitFor { near.ready(listOf(a, broken)) }
        assertEquals(setOf(a), near.get(listOf(a, broken)).keys)
        assertTrue("dati-1/14/1/2" in asked)
        // Chiesto di nuovo subito: quello arrivato non si riscarica, quello rotto aspetta.
        val before = asked.size
        near.want(listOf(a, broken))
        Thread.sleep(50)
        assertEquals(before, asked.size)
        near.close()
        // Senza rete, a un nuovo avvio, valgono i riquadri tenuti.
        online = false
        val again = NearTiles(dir, "mappa", fetch)
        again.want(listOf(a))
        waitFor { again.ready(listOf(a)) }
        assertEquals(1, again.get(listOf(a)).values.single().roads.size)
        again.close()
        // Con la rete bloccata quelli tenuti arrivano subito, anche se ce ne sono altri da scaricare.
        val stuck = NearTiles(dir, "mappa") { Thread.sleep(20_000); 200 to ByteArray(0) }
        stuck.want(listOf(5 to 5, 6 to 6, 7 to 7, 8 to 8, a))
        waitFor { stuck.get(listOf(a)).isNotEmpty() }
        stuck.close()
        // Dati nuovi: per questo avvio valgono ancora i vecchi, dal prossimo i nuovi, e i vecchi si buttano.
        val newer = { url: String -> asked.add(url); 200 to if (url == "mappa") """{"tiles":["dati-2/{z}/{x}/{y}"]}""".toByteArray() else handmadeTile(1000) }
        val first = NearTiles(dir, "mappa", newer)
        first.want(listOf(9 to 9))
        waitFor { first.ready(listOf(9 to 9)) && File(dir, "indirizzo.txt").readText().startsWith("dati-2") }
        assertTrue("dati-1/14/9/9" in asked)
        first.close()
        // Se i dati sono nuovi ma la rete non c'è, quelli di prima servono ancora.
        val offline = NearTiles(dir, "mappa") { throw java.io.IOException("senza rete") }
        offline.want(listOf(a))
        waitFor { offline.get(listOf(a)).isNotEmpty() }
        offline.close()
        val second = NearTiles(dir, "mappa", newer)
        second.want(listOf(a))
        waitFor { second.ready(listOf(a)) }
        assertTrue("dati-2/14/1/2" in asked)
        assertEquals(1, dir.listFiles()!!.count { it.isDirectory })
        second.close()
        // Un server che rifiuta non viene richiamato per ogni riquadro in coda.
        val refused = java.util.concurrent.atomic.AtomicInteger()
        val busy = NearTiles(dir, "mappa") { url ->
            if (url == "mappa") throw java.io.IOException("senza rete")
            refused.incrementAndGet()
            429 to ByteArray(0)
        }
        val many = (20 until 60).map { it to it }
        busy.want(many)
        waitFor { refused.get() > 0 }
        Thread.sleep(100)
        assertTrue("richieste ${refused.get()}", refused.get() <= 3)
        busy.close()
        dir.deleteRecursively()
    }

    /** Il telefono e il display usano gli stessi riquadri: chi lascia i suoi non toglie quelli dell'altro, e il contenuto si rilegge da disco. */
    @Test
    fun nearTilesForTwo() {
        val dir = java.nio.file.Files.createTempDirectory("riquadri").toFile()
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        val near = NearTiles(dir, "mappa") { url -> asked += url; 200 to if (url == "mappa") """{"tiles":["dati-1/{z}/{x}/{y}"]}""".toByteArray() else handmadeTile(1000) }
        fun waitFor(what: () -> Boolean) { for (i in 0 until 200) if (what()) return else Thread.sleep(10); fail("tempo scaduto") }
        val here = (0 until 30).map { it to 1 }
        val there = (0 until 30).map { it to 2 }
        near.want(here)
        near.want(there + here.take(5), NearTiles.DISPLAY)
        waitFor { near.ready(here) && near.ready(there) }
        // Più di quanti se ne tengono: resta comunque tutto quello che serve a uno dei due.
        near.want(here)
        near.want(there + here.take(5), NearTiles.DISPLAY)
        assertEquals(30, near.get(here).size)
        assertEquals(30, near.get(there).size)
        assertEquals("scaricati una volta sola", asked.size, asked.toSet().size)
        assertArrayEquals(handmadeTile(1000), near.raw(here[0]))
        assertNull(near.raw(99 to 99))
        // Lo schermo del telefono si chiude: al display resta il suo.
        near.want(emptyList())
        near.want(there + here.take(5), NearTiles.DISPLAY)
        assertEquals(30, near.get(there).size)
        assertEquals(5, near.get(here).size)
        // Non serve più a nessuno: la memoria si libera, e chi torna li ritrova su disco.
        near.want(emptyList(), NearTiles.DISPLAY)
        assertTrue(near.get(here + there).isEmpty())
        val before = asked.count { it != "mappa" }
        near.want(here)
        waitFor { near.ready(here) }
        assertEquals(before, asked.count { it != "mappa" })
        near.close()
        dir.deleteRecursively()
    }

    /** Chiudere l'app mentre i riquadri stanno arrivando non deve lasciare eccezioni non raccolte: su Android la farebbero cadere. */
    @Test
    fun nearTilesCloseQuietly() {
        val dir = java.nio.file.Files.createTempDirectory("riquadri").toFile()
        File(dir, "indirizzo.txt").writeText("dati-1/{z}/{x}/{y}")
        val uncaught = java.util.concurrent.atomic.AtomicInteger()
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, _ -> uncaught.incrementAndGet() }
        try {
            for (i in 0 until 300) {
                val near = NearTiles(dir, "mappa") { 200 to handmadeTile(1000) }
                if (i % 2 == 0) near.want((0 until 9).map { i to it })
                if (i % 4 == 0) Thread.sleep(1)
                near.close()
            }
            Thread.sleep(200)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
        }
        assertEquals(0, uncaught.get())
        dir.deleteRecursively()
    }

    /** Se il viaggio ripassa sulla strada appena fatta, la linea si ferma prima: alle spalle dell'auto non si colora niente. */
    @Test
    fun routeIsNotDrawnOnTheRoadJustDone() {
        // Un giro dell'isolato: 300 m a nord, poi est, sud, ovest, e di nuovo a nord sulla stessa strada.
        val path = listOf(p(0.0, 0.0), p(0.0, 300.0), p(200.0, 300.0), p(200.0, 100.0), p(0.0, 100.0), p(0.0, 900.0))
        val trip = DemoTrip.of(path, Directed(emptyList(), emptyList()), emptyList(), 1500.0)
        // A 250 m: il ritorno su quella strada comincia a 900 m.
        assertEquals(900.0, trip.shownTo(250.0, 4000.0), 15.0)
        // Dopo la prima svolta quella strada è di fianco, e ci si deve tornare: è colorata. Lo è anche mentre la si rifà.
        assertEquals(trip.length, trip.shownTo(400.0, 4000.0), 1.0)
        assertEquals(trip.length, trip.shownTo(950.0, 4000.0), 1.0)
        // Se invece ci si torna molto più avanti, dopo la svolta resta spenta.
        val far = DemoTrip.of(listOf(p(0.0, 0.0), p(0.0, 300.0), p(900.0, 300.0), p(900.0, 100.0), p(0.0, 100.0), p(0.0, 900.0)),
            Directed(emptyList(), emptyList()), emptyList(), 3000.0)
        assertEquals(2300.0, far.shownTo(400.0, 4000.0), 15.0)
        // All'inizio non c'è ancora strada fatta: si vede tutto. Attraversarla di traverso non conta.
        assertEquals(trip.length, trip.shownTo(20.0, 4000.0), 1.0)
        val cross = DemoTrip.of(listOf(p(0.0, 0.0), p(0.0, 300.0), p(200.0, 300.0), p(200.0, 100.0), p(-400.0, 100.0)),
            Directed(emptyList(), emptyList()), emptyList(), 1500.0)
        assertEquals(cross.length, cross.shownTo(250.0, 4000.0), 1.0)
    }
}
